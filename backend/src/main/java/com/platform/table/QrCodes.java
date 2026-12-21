package com.platform.table;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.security.Secrets;
import com.platform.common.storage.Pictures;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.menu.MenuReader;
import com.platform.menu.PublicMenu;
import com.platform.restaurant.Branches;
import com.platform.restaurant.Restaurants;
import com.platform.subscription.Entitlements;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * A QR code holds a random public ID and nothing else. The server decides which restaurant, branch and table
 * it means, so a code cannot be edited to point at another table, and replacing it switches off old prints.
 */
@Service
class QrCodes {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Code(UUID id, UUID branchId, UUID tableId, String url, String pngUrl, String pdfUrl) {}

    record BranchName(UUID id, String name) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Greeting(String restaurantName, String logoUrl, String branchName, boolean signInRequired, List<BranchName> branches) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Visit(UUID sessionId, UUID branchId, String tableLabel, PublicMenu menu) {}

    record Design(String foreground, boolean logo) {}

    private record Place(UUID tenantId, UUID branchId, UUID tableId) {}

    private record Drawing(String url, Design design, String logoKey, String restaurant, String label) {}

    private static final String COLUMNS = "SELECT id, branch_id, table_id, public_id FROM qr_code WHERE tenant_id = current_tenant() AND revoked_at IS NULL";

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Entitlements entitlements;
    private final Restaurants restaurants;
    private final Branches branches;
    private final MenuReader menu;
    private final TableSessions sessions;
    private final Pictures pictures;
    private final AuditLog audit;
    private final ObjectMapper json;
    private final String origin;

    QrCodes(JdbcClient jdbc, TenantTransactions transactions, Entitlements entitlements, Restaurants restaurants, Branches branches, MenuReader menu, TableSessions sessions, Pictures pictures,
            AuditLog audit, ObjectMapper json, @Value("${platform.public-origin}") String origin) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.entitlements = entitlements;
        this.restaurants = restaurants;
        this.branches = branches;
        this.menu = menu;
        this.sessions = sessions;
        this.pictures = pictures;
        this.audit = audit;
        this.json = json;
        this.origin = origin;
    }

    List<Code> list(Actor actor) {
        return transactions.in(actor.tenant(), () -> jdbc.sql(COLUMNS + " ORDER BY created_at").query((r, n) -> code(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getString(4))).list().stream()
                .filter(c -> c.branchId() == null ? actor.allBranches() : actor.worksAt(c.branchId())).toList());
    }

    Code create(Actor actor, UUID branchId, UUID tableId, String foreground, boolean logo) {
        String colour = foreground == null ? "#000000" : foreground;
        if (!QrImages.darkEnough(colour)) {
            throw ApiException.field("foreground", "Choose a darker colour, or phones will not read the code.");
        }
        if (branchId == null && tableId == null && !actor.allBranches()) {
            throw ApiException.field("branchId", "Choose a branch.");
        }
        return transactions.in(actor.tenant(), () -> {
            UUID branch = branchId;
            if (tableId != null) {
                branch = jdbc.sql("SELECT branch_id FROM dining_table WHERE id = ? AND is_active").param(tableId).query(UUID.class).optional().orElseThrow(() -> ApiException.field("tableId", "Choose a table that is in use."));
                if (branchId != null && !branchId.equals(branch)) {
                    throw ApiException.field("tableId", "This table is at another branch.");
                }
            }
            if (branch != null) {
                actor.requireBranch(branch);
                branches.trading(jdbc, branch);
            }
            if (logo && restaurants.profile(actor.tenantId()).logoUrl() == null) {
                throw ApiException.field("logo", "Add your logo in Settings first.");
            }
            jdbc.sql("UPDATE qr_code SET revoked_at = now() WHERE tenant_id = current_tenant() AND revoked_at IS NULL AND branch_id IS NOT DISTINCT FROM ?::uuid AND table_id IS NOT DISTINCT FROM ?::uuid").param(branch).param(tableId).update();
            UUID id = UUID.randomUUID();
            String publicId = Secrets.token();
            jdbc.sql("INSERT INTO qr_code (id, tenant_id, branch_id, table_id, public_id, design) VALUES (?, ?, ?::uuid, ?::uuid, ?, ?::jsonb)").param(id).param(actor.tenantId()).param(branch).param(tableId).param(publicId)
                    .param(json.writeValueAsString(new Design(colour, logo))).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Made a QR code", "qr_code", id, null, null, null));
            return code(id, branch, tableId, publicId);
        });
    }

    byte[] image(Actor actor, UUID id, boolean pdf) {
        Drawing d = transactions.in(actor.tenant(), () -> {
            record Row(UUID branchId, String publicId, String design, String logoKey, String restaurant, String label) {}
            Row r = jdbc.sql("""
                    SELECT q.branch_id, q.public_id, q.design::text AS design, t.logo_key, t.name AS restaurant, coalesce('Table ' || d.label, b.name) AS label
                      FROM qr_code q JOIN tenant t ON t.id = q.tenant_id LEFT JOIN dining_table d ON d.id = q.table_id LEFT JOIN branch b ON b.id = q.branch_id
                     WHERE q.tenant_id = current_tenant() AND q.id = ? AND q.revoked_at IS NULL""").param(id).query(Row.class).optional().orElseThrow(ApiException::notFound);
            if (r.branchId() != null) {
                actor.requireBranch(r.branchId());
            }
            return new Drawing(origin + "/q/" + r.publicId(), json.readValue(r.design(), Design.class), r.logoKey(), r.restaurant(), r.label());
        });
        // The logo is fetched after the transaction, so a slow store does not hold a database connection.
        byte[] logo = d.design().logo() && d.logoKey() != null ? pictures.load(d.logoKey()) : null;
        return pdf ? QrImages.pdf(d.url(), d.design().foreground(), logo, d.restaurant(), d.label()) : QrImages.png(d.url(), d.design().foreground(), logo);
    }

    /** Names the restaurant before sign-in. The menu waits until the phone is verified. */
    Greeting greet(String publicId) {
        Place place = resolve(publicId, null);
        return transactions.in(new TenantContext(place.tenantId(), null), () -> {
            Restaurants.Profile r = restaurants.profile(place.tenantId());
            List<BranchName> open = jdbc.sql("SELECT id, name FROM branch WHERE tenant_id = current_tenant() AND status = 'OPEN' AND (?::uuid IS NULL OR id = ?::uuid) ORDER BY name").param(place.branchId()).param(place.branchId()).query(BranchName.class).list();
            String branch = place.branchId() == null ? null : jdbc.sql("SELECT name FROM branch WHERE id = ?").param(place.branchId()).query(String.class).single();
            return new Greeting(r.name(), r.logoUrl(), branch, true, open);
        });
    }

    Visit visit(Actor actor, String publicId, UUID chosenBranch) {
        if (actor.kind() != Actor.Kind.CUSTOMER) {
            throw new AccessDeniedException("Only customers order from a QR code");
        }
        Place place = resolve(publicId, actor.userId());
        UUID branchId = Objects.requireNonNullElse(place.branchId(), chosenBranch == null ? new UUID(0, 0) : chosenBranch);
        if (place.branchId() == null && chosenBranch == null) {
            throw ApiException.field("branchId", "Choose a branch.");
        }
        return transactions.in(new TenantContext(place.tenantId(), actor.userId()), () -> {
            Branches.Trading branch = branches.trading(jdbc, branchId);
            branch.requireOpen();
            TableSessions.Visit visit = place.tableId() == null ? null : sessions.join(place.tenantId(), place.tableId());
            PublicMenu shown = new PublicMenu(restaurants.profile(place.tenantId()), branchId, menu.publicMenu(branchId, branch.zone()));
            return new Visit(visit == null ? null : visit.id(), branchId, visit == null ? null : visit.tableLabel(), shown);
        });
    }

    private Place resolve(String publicId, UUID userId) {
        Place place = jdbc.sql("SELECT tenant_id, branch_id, table_id FROM resolve_qr(?)").param(publicId).query(Place.class).optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "This QR code is no longer in use. Please ask the staff for help."));
        try {
            entitlements.require(new TenantContext(place.tenantId(), userId), "qr.ordering", true);
        } catch (ApiException e) { // the restaurant's plan is not the customer's business
            throw new ApiException(ErrorCode.CONFLICT, "This restaurant is not taking orders by phone right now. Please ask the staff for help.");
        }
        return place;
    }

    private Code code(UUID id, UUID branchId, UUID tableId, String publicId) {
        String image = "/api/v1/qr-codes/" + id + "/image.";
        return new Code(id, branchId, tableId, origin + "/q/" + publicId, image + "png", image + "pdf");
    }
}
