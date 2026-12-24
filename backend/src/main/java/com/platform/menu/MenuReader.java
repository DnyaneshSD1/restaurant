package com.platform.menu;

import com.platform.common.storage.Pictures;
import com.platform.menu.MenuData.Addon;
import com.platform.menu.MenuData.AddonGroup;
import com.platform.menu.MenuData.ComboPart;
import com.platform.menu.MenuData.Item;
import com.platform.menu.MenuData.PublicCategory;
import com.platform.menu.MenuData.PublicItem;
import com.platform.menu.MenuData.Schedule;
import com.platform.menu.MenuData.Variant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Reads the menu: as it was set up, for the portal, and as it is sold at one branch at this moment. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class MenuReader {
    /** One dish as sold at a branch now. The order module prices from this and from nothing the customer sends. */
    public record Sold(PublicItem item, String category, String taxCode, List<String> includes) {}

    record BranchRow(Long price, boolean available, Instant soldOutUntil) {}

    private final JdbcClient jdbc;
    private final CategoryRepository categories;
    private final ItemRepository items;
    private final VariantRepository variants;
    private final GroupRepository groups;
    private final AddonRepository addons;
    private final Pictures pictures;
    private final Clock clock;

    MenuReader(JdbcClient jdbc, CategoryRepository categories, ItemRepository items, VariantRepository variants, GroupRepository groups, AddonRepository addons, Pictures pictures, Clock clock) {
        this.jdbc = jdbc;
        this.categories = categories;
        this.items = items;
        this.variants = variants;
        this.groups = groups;
        this.addons = addons;
        this.pictures = pictures;
        this.clock = clock;
    }

    List<AddonGroup> addonGroups() {
        Map<UUID, List<Addon>> byGroup = addons.findAllByOrderByPositionAsc().stream()
                .collect(Collectors.groupingBy(a -> a.groupId, Collectors.mapping(a -> new Addon(a.id, a.name, a.price, a.available), Collectors.toList())));
        return groups.findAllByOrderByNameAsc().stream().map(g -> new AddonGroup(g.id, g.name, g.min, g.max, byGroup.getOrDefault(g.id, List.of()))).toList();
    }

    List<Item> items() {
        Map<UUID, List<Variant>> sizes = variants.findByArchivedAtIsNullOrderByPositionAsc().stream()
                .collect(Collectors.groupingBy(v -> v.itemId, Collectors.mapping(v -> new Variant(v.id, v.name, v.price), Collectors.toList())));
        Map<UUID, AddonGroup> allGroups = addonGroups().stream().collect(Collectors.toMap(AddonGroup::id, Function.identity()));
        Map<UUID, List<AddonGroup>> itemGroups = pairs("SELECT menu_item_id, addon_group_id FROM menu_item_addon_group", r -> allGroups.get(r.getObject(2, UUID.class)));
        Map<UUID, List<ComboPart>> combos = pairs("SELECT combo_item_id, component_item_id, quantity FROM combo_component", r -> new ComboPart(r.getObject(2, UUID.class), r.getInt(3)));
        Map<UUID, List<Schedule>> schedules = pairs("SELECT menu_item_id, kind, branch_id, weekdays, to_char(starts, 'HH24:MI'), to_char(ends, 'HH24:MI'), price_paise FROM menu_item_schedule ORDER BY kind, starts",
                r -> new Schedule(r.getString(2), r.getObject(3, UUID.class), Arrays.stream((Short[]) r.getArray(4).getArray()).map(Short::intValue).toList(), r.getString(5), r.getString(6), r.getObject(7, Long.class)));
        return items.findByArchivedAtIsNullOrderByNameAsc().stream().map(i -> new Item(i.id, i.categoryId, i.name, i.description, pictures.url(i.imageKey), i.diet, List.copyOf(i.allergens), i.price, i.taxCode, i.visible,
                sizes.getOrDefault(i.id, List.of()), itemGroups.getOrDefault(i.id, List.of()).stream().sorted(Comparator.comparing(AddonGroup::name)).toList(), combos.getOrDefault(i.id, List.of()), schedules.getOrDefault(i.id, List.of()), i.version)).toList();
    }

    Map<UUID, BranchRow> branchRows(UUID branchId) {
        Map<UUID, BranchRow> rows = new HashMap<>();
        jdbc.sql("SELECT menu_item_id, price_paise, is_available, sold_out_until FROM branch_menu_item WHERE branch_id = ?").param(branchId).query(r -> {
            OffsetDateTime until = r.getObject(4, OffsetDateTime.class);
            rows.put(r.getObject(1, UUID.class), new BranchRow(r.getObject(2, Long.class), r.getBoolean(3), until == null ? null : until.toInstant()));
        });
        return rows;
    }

    /** Everything on show at the branch, sold out or not, in menu order. */
    /** A dish's name and sizes, for recipes. Empty when this restaurant has no such dish. */
    public record Shape(String name, Map<UUID, String> variants) {}

    public java.util.Optional<Shape> shape(UUID itemId) {
        return jdbc.sql("SELECT name FROM menu_item WHERE tenant_id = current_tenant() AND id = ?").param(itemId).query(String.class).optional().map(name -> {
            Map<UUID, String> sizes = new java.util.LinkedHashMap<>();
            jdbc.sql("SELECT id, name FROM menu_item_variant WHERE tenant_id = current_tenant() AND menu_item_id = ? ORDER BY price_paise, name").param(itemId).query(r -> {
                sizes.put(r.getObject(1, UUID.class), r.getString(2));
            });
            return new Shape(name, sizes);
        });
    }

    public Map<UUID, Sold> sold(UUID branchId, ZoneId zone) {
        ZonedDateTime now = clock.instant().atZone(zone);
        Map<UUID, BranchRow> branch = branchRows(branchId);
        List<Item> all = items();
        Map<UUID, Item> byId = all.stream().collect(Collectors.toMap(Item::id, Function.identity()));
        Map<UUID, List<Item>> byCategory = all.stream().filter(Item::visible).collect(Collectors.groupingBy(Item::categoryId));
        Map<UUID, Sold> result = new LinkedHashMap<>();
        for (Entities.Category c : categories.findAllByOrderByPositionAscNameAsc()) {
            if (!c.visible) {
                continue;
            }
            for (Item i : byCategory.getOrDefault(c.id, List.of())) {
                BranchRow here = branch.getOrDefault(i.id(), new BranchRow(null, true, null));
                List<Schedule> mine = i.schedules().stream().filter(s -> s.branchId() == null || s.branchId().equals(branchId)).toList();
                // A combo is sold out as soon as one of its parts is.
                boolean available = inStock(here, now) && onNow(mine, now) && i.combo().stream().allMatch(p -> byId.containsKey(p.menuItemId()) && inStock(branch.get(p.menuItemId()), now));
                List<String> includes = i.combo().stream().filter(p -> byId.containsKey(p.menuItemId())).map(p -> p.quantity() + " × " + byId.get(p.menuItemId()).name()).toList();
                // Sizes carry their own prices. Without sizes: a running happy hour, else the branch's price, else the usual one.
                long price = i.variants().isEmpty() ? happyHour(mine, now).orElse(here.price() == null ? i.price() : here.price())
                        : i.variants().stream().mapToLong(Variant::price).min().orElseThrow();
                result.put(i.id(), new Sold(new PublicItem(i.id(), i.name(), i.description(), i.imageUrl(), i.diet(), i.allergens(), price, available, i.variants(), i.addonGroups()), c.name, i.taxCode(), includes));
            }
        }
        return result;
    }

    public List<PublicCategory> publicMenu(UUID branchId, ZoneId zone) {
        Map<String, List<PublicItem>> grouped = new LinkedHashMap<>();
        sold(branchId, zone).values().forEach(s -> grouped.computeIfAbsent(s.category(), k -> new ArrayList<>()).add(s.item()));
        return grouped.entrySet().stream().map(e -> new PublicCategory(e.getKey(), e.getValue())).toList();
    }

    private static boolean inStock(BranchRow row, ZonedDateTime now) {
        return row == null || row.available() && (row.soldOutUntil() == null || row.soldOutUntil().isBefore(now.toInstant()));
    }

    private static boolean onNow(List<Schedule> schedules, ZonedDateTime now) {
        List<Schedule> limits = schedules.stream().filter(s -> "AVAILABILITY".equals(s.kind())).toList();
        return limits.isEmpty() || limits.stream().anyMatch(s -> covers(s, now));
    }

    private static Optional<Long> happyHour(List<Schedule> schedules, ZonedDateTime now) {
        return schedules.stream().filter(s -> "PRICE".equals(s.kind()) && covers(s, now)).map(Schedule::price).filter(Objects::nonNull).min(Comparator.naturalOrder());
    }

    /** A period that ends before it starts runs past midnight and belongs to the day it began. */
    static boolean covers(Schedule s, ZonedDateTime now) {
        LocalTime starts = LocalTime.parse(s.starts());
        LocalTime ends = LocalTime.parse(s.ends());
        LocalTime time = now.toLocalTime();
        int today = now.getDayOfWeek().getValue();
        if (starts.isBefore(ends)) {
            return s.weekdays().contains(today) && !time.isBefore(starts) && time.isBefore(ends);
        }
        int yesterday = today == 1 ? 7 : today - 1;
        return (s.weekdays().contains(today) && !time.isBefore(starts)) || (s.weekdays().contains(yesterday) && time.isBefore(ends));
    }

    private interface Reader<T> {
        T read(ResultSet r) throws SQLException;
    }

    private <T> Map<UUID, List<T>> pairs(String sql, Reader<T> reader) {
        Map<UUID, List<T>> result = new HashMap<>();
        jdbc.sql(sql).query(r -> {
            result.computeIfAbsent(r.getObject(1, UUID.class), k -> new ArrayList<>()).add(reader.read(r));
        });
        return result;
    }
}
