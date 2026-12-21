package com.platform.order;

import com.platform.common.web.ApiException;
import com.platform.menu.MenuData.Addon;
import com.platform.menu.MenuData.AddonGroup;
import com.platform.menu.MenuData.Variant;
import com.platform.menu.MenuReader;
import com.platform.order.OrderData.LineInput;
import com.platform.restaurant.Branches;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Works out what an order costs from the menu in the database. Nothing a client says about money is read. */
@Service
class Pricing {
    record Choice(String name, long price) {}

    record Line(UUID menuItemId, UUID variantId, String name, int quantity, long unit, int taxBps, List<Choice> choices, String instructions) {
        long total() {
            return unit * quantity;
        }
    }

    record Priced(List<Line> lines, Set<UUID> unavailable, String taxTreatment) {}

    private final JdbcClient jdbc;
    private final MenuReader menu;

    Pricing(JdbcClient jdbc, MenuReader menu) {
        this.jdbc = jdbc;
        this.menu = menu;
    }

    Priced price(Branches.Trading branch, List<LineInput> wanted) {
        Map<UUID, MenuReader.Sold> sold = menu.sold(branch.id(), branch.zone());
        String treatment = switch (branch.taxScheme()) {
            case "REGULAR" -> "RESTAURANT_PAYS";
            case "COMPOSITION" -> "COMPOSITION"; // pays GST itself and may not charge it to guests
            default -> "UNREGISTERED";
        };
        Map<String, Integer> rates = "RESTAURANT_PAYS".equals(treatment) ? rates() : Map.of();
        List<Line> lines = new ArrayList<>();
        Set<UUID> unavailable = new LinkedHashSet<>();
        for (int i = 0; i < wanted.size(); i++) {
            LineInput w = wanted.get(i);
            MenuReader.Sold s = sold.get(w.menuItemId());
            if (s == null || !s.item().available()) {
                unavailable.add(w.menuItemId());
                continue;
            }
            lines.add(line(w, s, rates.getOrDefault(s.taxCode(), 0), "lines[" + i + "]"));
        }
        return new Priced(lines, unavailable, treatment);
    }

    private static Line line(LineInput w, MenuReader.Sold s, int taxBps, String field) {
        String name = s.item().name();
        long unit = s.item().price();
        if (s.item().variants().isEmpty() == (w.variantId() != null)) {
            throw ApiException.field(field + ".variantId", s.item().variants().isEmpty() ? name + " has no sizes." : "Choose a size for " + name + ".");
        }
        if (w.variantId() != null) {
            Variant v = s.item().variants().stream().filter(x -> x.id().equals(w.variantId())).findFirst()
                    .orElseThrow(() -> ApiException.field(field + ".variantId", "Choose a size for " + s.item().name() + "."));
            name += " (" + v.name() + ")";
            unit = v.price();
        }
        Set<UUID> chosen = new HashSet<>(w.addonIds() == null ? List.of() : w.addonIds());
        List<Choice> choices = new ArrayList<>(s.includes().stream().map(x -> new Choice(x, 0)).toList());
        for (AddonGroup g : s.item().addonGroups()) {
            List<Addon> picked = g.addons().stream().filter(a -> chosen.remove(a.id())).toList();
            if (picked.size() < g.minChoices() || picked.size() > g.maxChoices()) {
                throw ApiException.field(field + ".addonIds", g.name() + ": choose " + (g.minChoices() == g.maxChoices() ? "" + g.minChoices() : g.minChoices() + " to " + g.maxChoices()) + ".");
            }
            for (Addon a : picked) {
                if (!a.available()) {
                    throw ApiException.field(field + ".addonIds", a.name() + " is not available now.");
                }
                choices.add(new Choice(a.name(), a.price()));
                unit += a.price();
            }
        }
        if (!chosen.isEmpty()) {
            throw ApiException.field(field + ".addonIds", "A choice for " + name + " is no longer offered.");
        }
        String instructions = w.instructions() == null || w.instructions().isBlank() ? null : w.instructions().strip();
        return new Line(w.menuItemId(), w.variantId(), name, w.quantity(), unit, taxBps, choices, instructions);
    }

    private Map<String, Integer> rates() {
        return jdbc.sql("SELECT DISTINCT ON (code) code, rate_bps FROM tax_rate WHERE valid_from <= current_date ORDER BY code, valid_from DESC")
                .query((r, n) -> Map.entry(r.getString(1), r.getInt(2))).list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /**
     * GST is worked out once per rate, not per line, so adding a dish later gives the same total as ordering it at
     * the start. Half goes to the centre and half to the state; rounding the half keeps the two equal on the invoice.
     */
    static long tax(List<Line> lines) {
        Map<Integer, Long> byRate = new TreeMap<>();
        lines.forEach(l -> byRate.merge(l.taxBps(), l.total(), Long::sum));
        return byRate.entrySet().stream().mapToLong(e -> 2 * ((e.getValue() * e.getKey() + 10_000) / 20_000)).sum();
    }
}
