package com.platform.tenant;

import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class Tenants {
    public enum Status { PENDING, ACTIVE, SUSPENDED, CLOSED, REJECTED }

    // Page names of the portal; the database refuses them too.
    private static final Set<String> RESERVED = Set.of("dashboard", "orders", "menu", "inventory", "billing", "payments", "employees", "settings",
            "tables", "branches", "audit-log", "support", "kitchen", "reports", "delivery", "deliveries", "integrations", "insights", "floor", "purchasing", "subscription");
    private static final Map<Status, Set<Status>> MOVES = Map.of(
            Status.PENDING, Set.of(Status.ACTIVE, Status.REJECTED), Status.ACTIVE, Set.of(Status.SUSPENDED, Status.CLOSED),
            Status.SUSPENDED, Set.of(Status.ACTIVE, Status.CLOSED), Status.CLOSED, Set.of(), Status.REJECTED, Set.of());

    /** Adds the city, then a number, until the address is free: spice-house, spice-house-pune, spice-house-pune-2. */
    public void create(JdbcClient jdbc, UUID id, String name, String city, List<String> cuisines) {
        String base = slug(name);
        for (int attempt = 0; attempt < 50; attempt++) {
            String slug = attempt == 0 ? base : attempt == 1 ? base + "-" + slug(city) : base + "-" + slug(city) + "-" + attempt;
            if (RESERVED.contains(slug)) {
                continue;
            }
            int made = jdbc.sql("INSERT INTO tenant (id, slug, name, cuisines) VALUES (?, ?, ?, ?) ON CONFLICT (slug) DO NOTHING")
                    .param(id).param(slug).param(name).param(cuisines.toArray(String[]::new)).update();
            if (made == 1) {
                return;
            }
        }
        throw new ApiException(ErrorCode.CONFLICT, "Too many restaurants share this name. Please add something to it.");
    }

    public Status changeStatus(JdbcClient jdbc, UUID id, Status to) {
        Status from = jdbc.sql("SELECT status FROM tenant WHERE id = ? FOR UPDATE").param(id).query(String.class).optional().map(Status::valueOf).orElseThrow(ApiException::notFound);
        if (!MOVES.get(from).contains(to)) {
            throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "A restaurant that is " + from.name().toLowerCase(Locale.ROOT) + " cannot become " + to.name().toLowerCase(Locale.ROOT) + ".");
        }
        jdbc.sql("UPDATE tenant SET status = ? WHERE id = ?").param(to.name()).param(id).update();
        return from;
    }

    static String slug(String text) {
        String plain = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replace("&", " and ").replaceAll("['’]", "").replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        // A name written only in another script still needs a web address.
        return plain.isEmpty() ? "restaurant" : plain.substring(0, Math.min(60, plain.length())).replaceAll("-$", "");
    }
}
