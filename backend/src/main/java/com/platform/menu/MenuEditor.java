package com.platform.menu;

import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.events.Outbox;
import com.platform.common.security.Actor;
import com.platform.common.storage.Pictures;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.menu.MenuData.AddonGroup;
import com.platform.menu.MenuData.BranchItem;
import com.platform.menu.MenuData.Category;
import com.platform.menu.MenuData.Item;
import com.platform.menu.MenuData.ItemInput;
import com.platform.menu.MenuData.Schedule;
import com.platform.menu.MenuData.Variant;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class MenuEditor {
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final MenuReader reader;
    private final CategoryRepository categories;
    private final ItemRepository items;
    private final VariantRepository variants;
    private final GroupRepository groups;
    private final AddonRepository addons;
    private final Pictures pictures;
    private final Outbox outbox;
    private final AuditLog audit;
    private final Clock clock;

    private final org.springframework.context.ApplicationEventPublisher events;

    MenuEditor(JdbcClient jdbc, TenantTransactions transactions, MenuReader reader, CategoryRepository categories, ItemRepository items, VariantRepository variants, GroupRepository groups,
               AddonRepository addons, Pictures pictures, Outbox outbox, AuditLog audit, Clock clock, org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.reader = reader;
        this.categories = categories;
        this.items = items;
        this.variants = variants;
        this.groups = groups;
        this.addons = addons;
        this.pictures = pictures;
        this.outbox = outbox;
        this.audit = audit;
        this.clock = clock;
    }

    List<Category> categories(Actor actor) {
        return transactions.in(actor.tenant(), () -> categories.findAllByOrderByPositionAscNameAsc().stream().map(MenuEditor::view).toList());
    }

    Category saveCategory(Actor actor, UUID id, Category input) {
        return transactions.in(actor.tenant(), () -> {
            Entities.Category c = id == null ? new Entities.Category() : categories.findById(id).orElseThrow(ApiException::notFound);
            c.tenantId = actor.tenantId();
            c.name = input.name().strip();
            c.position = input.position();
            c.visible = input.visible();
            categories.saveAndFlush(c);
            changed(actor, c.id);
            return view(c);
        });
    }

    List<Item> items(Actor actor) {
        return transactions.in(actor.tenant(), reader::items);
    }

    List<AddonGroup> groups(Actor actor) {
        return transactions.in(actor.tenant(), reader::addonGroups);
    }

    Item saveItem(Actor actor, UUID id, ItemInput input) {
        return transactions.in(actor.tenant(), () -> {
            Entities.Item item = id == null ? new Entities.Item() : items.findByIdAndArchivedAtIsNull(id).orElseThrow(ApiException::notFound);
            if (id != null && !Objects.equals(input.version(), item.version)) {
                throw new ApiException(ErrorCode.CONFLICT, "Someone else changed this item. Reload it and try again.");
            }
            long before = item.price;
            write(actor, item, input);
            // The version must move even when only sizes or schedules changed.
            jdbc.sql("UPDATE menu_item SET version = version + 1 WHERE id = ?").param(item.id).update();
            changed(actor, item.id);
            if (id == null || before != input.price()) {
                audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, id == null ? "Added a menu item" : "Changed a menu price", "menu_item", item.id,
                        id == null ? null : Map.of("price", before), Map.of("name", item.name, "price", item.price), null));
            }
            return reload(item.id);
        });
    }

    /** Also used by the import, inside its own transaction. */
    void write(Actor actor, Entities.Item item, ItemInput in) {
        if (!categories.existsById(in.categoryId())) {
            throw ApiException.field("categoryId", "Choose a category.");
        }
        if (jdbc.sql("SELECT count(*) FROM tax_rate WHERE code = ?").param(in.taxCode()).query(Long.class).single() == 0) {
            throw ApiException.field("taxCode", "Choose a GST rate.");
        }
        item.tenantId = actor.tenantId();
        item.categoryId = in.categoryId();
        item.name = in.name().strip();
        item.description = in.description() == null || in.description().isBlank() ? null : in.description().strip();
        item.diet = in.diet();
        item.allergens = in.allergens() == null ? new ArrayList<>() : new ArrayList<>(in.allergens());
        item.price = in.price();
        item.taxCode = in.taxCode();
        item.visible = in.visible() == null || in.visible();
        item.combo = in.combo() != null && !in.combo().isEmpty();
        if (in.imageUploadId() != null) {
            item.imageKey = pictures.key(jdbc, "imageUploadId", in.imageUploadId());
        }
        items.saveAndFlush(item);
        if (in.variants() != null) {
            writeVariants(actor, item.id, in.variants());
        }
        if (in.addonGroupIds() != null) {
            writeGroups(actor, item.id, in.addonGroupIds());
        }
        if (in.combo() != null) {
            jdbc.sql("DELETE FROM combo_component WHERE combo_item_id = ?").param(item.id).update();
            in.combo().forEach(p -> {
                if (p.menuItemId().equals(item.id) || items.findByIdAndArchivedAtIsNull(p.menuItemId()).isEmpty()) {
                    throw ApiException.field("combo", "Choose other items from this menu.");
                }
                jdbc.sql("INSERT INTO combo_component (tenant_id, combo_item_id, component_item_id, quantity) VALUES (?, ?, ?, ?)").param(actor.tenantId()).param(item.id).param(p.menuItemId()).param(p.quantity()).update();
            });
        }
        if (in.schedules() != null) {
            writeSchedules(actor, item.id, in.schedules());
        }
    }

    private void writeVariants(Actor actor, UUID itemId, List<Variant> wanted) {
        Set<String> names = new HashSet<>();
        if (!wanted.stream().allMatch(v -> names.add(v.name().strip().toLowerCase()))) {
            throw ApiException.field("variants", "Give each size a different name.");
        }
        Map<UUID, Entities.Variant> now = variants.findByItemIdAndArchivedAtIsNull(itemId).stream().collect(Collectors.toMap(v -> v.id, Function.identity()));
        Set<UUID> kept = wanted.stream().map(Variant::id).filter(Objects::nonNull).collect(Collectors.toSet());
        now.values().stream().filter(v -> !kept.contains(v.id)).forEach(v -> v.archivedAt = clock.instant());
        variants.flush(); // frees the names of removed sizes before they are used again
        short position = 0;
        for (Variant v : wanted) {
            Entities.Variant row = v.id() == null ? new Entities.Variant() : now.get(v.id());
            if (row == null) {
                throw ApiException.field("variants", "Reload this item and try again.");
            }
            row.tenantId = actor.tenantId();
            row.itemId = itemId;
            row.name = v.name().strip();
            row.price = v.price();
            row.position = position++;
            variants.save(row);
        }
        variants.flush();
    }

    private void writeGroups(Actor actor, UUID itemId, List<UUID> wanted) {
        if (groups.findAllById(wanted).size() != Set.copyOf(wanted).size()) {
            throw ApiException.field("addonGroupIds", "Choose from your add-on groups.");
        }
        jdbc.sql("DELETE FROM menu_item_addon_group WHERE menu_item_id = ?").param(itemId).update();
        Set.copyOf(wanted).forEach(g -> jdbc.sql("INSERT INTO menu_item_addon_group (tenant_id, menu_item_id, addon_group_id) VALUES (?, ?, ?)").param(actor.tenantId()).param(itemId).param(g).update());
    }

    private void writeSchedules(Actor actor, UUID itemId, List<Schedule> wanted) {
        jdbc.sql("DELETE FROM menu_item_schedule WHERE menu_item_id = ?").param(itemId).update();
        for (Schedule s : wanted) {
            if ("PRICE".equals(s.kind()) == (s.price() == null)) {
                throw ApiException.field("schedules", "PRICE".equals(s.kind()) ? "Enter the happy-hour price." : "Only happy hours have a price.");
            }
            if (s.starts().equals(s.ends())) {
                throw ApiException.field("schedules", "The end time must differ from the start.");
            }
            if (s.branchId() != null) {
                actor.requireBranch(s.branchId());
            }
            jdbc.sql("INSERT INTO menu_item_schedule (tenant_id, menu_item_id, branch_id, kind, weekdays, starts, ends, price_paise) VALUES (?, ?, ?::uuid, ?, ?::smallint[], ?::time, ?::time, ?::bigint)")
                    .param(actor.tenantId()).param(itemId).param(s.branchId()).param(s.kind()).param(s.weekdays().stream().map(String::valueOf).toArray(String[]::new)).param(s.starts()).param(s.ends()).param(s.price()).update();
        }
    }

    void archive(Actor actor, UUID id) {
        transactions.in(actor.tenant(), () -> {
            Entities.Item item = items.findByIdAndArchivedAtIsNull(id).orElseThrow(ApiException::notFound);
            List<String> combos = jdbc.sql("SELECT i.name FROM combo_component c JOIN menu_item i ON i.id = c.combo_item_id WHERE c.component_item_id = ? AND i.archived_at IS NULL ORDER BY 1").param(id).query(String.class).list();
            if (!combos.isEmpty()) {
                throw new ApiException(ErrorCode.CONFLICT, "Take it out of these combos first: " + String.join(", ", combos) + ".");
            }
            item.archivedAt = clock.instant();
            items.saveAndFlush(item);
            changed(actor, id);
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Removed a menu item", "menu_item", id, Map.of("name", item.name), null, null));
            return null;
        });
    }

    AddonGroup saveGroup(Actor actor, UUID id, AddonGroup in) {
        if (in.minChoices() > in.maxChoices() || in.minChoices() > in.addons().size()) {
            throw ApiException.field("minChoices", "There are not that many choices.");
        }
        return transactions.in(actor.tenant(), () -> {
            Entities.Group g = id == null ? new Entities.Group() : groups.findById(id).orElseThrow(ApiException::notFound);
            g.tenantId = actor.tenantId();
            g.name = in.name().strip();
            g.min = (short) in.minChoices();
            g.max = (short) in.maxChoices();
            groups.saveAndFlush(g);
            Map<UUID, Entities.Addon> now = addons.findByGroupId(g.id).stream().collect(Collectors.toMap(a -> a.id, Function.identity()));
            short position = 0;
            for (MenuData.Addon a : in.addons()) {
                Entities.Addon row = a.id() == null ? new Entities.Addon() : now.remove(a.id());
                if (row == null) {
                    throw ApiException.field("addons", "Reload this group and try again.");
                }
                row.tenantId = actor.tenantId();
                row.groupId = g.id;
                row.name = a.name().strip();
                row.price = a.price();
                row.available = a.available();
                row.position = position++;
                addons.save(row);
            }
            addons.deleteAll(now.values()); // orders keep their own copy of what was chosen
            addons.flush();
            changed(actor, g.id);
            return reader.addonGroups().stream().filter(x -> x.id().equals(g.id)).findFirst().orElseThrow();
        });
    }

    List<BranchItem> branchItems(Actor actor, UUID branchId) {
        actor.requireBranch(branchId);
        return transactions.in(actor.tenant(), () -> reader.branchRows(branchId).entrySet().stream()
                .map(e -> new BranchItem(e.getKey(), e.getValue().price(), e.getValue().available(), e.getValue().soldOutUntil())).toList());
    }

    BranchItem setBranchItem(Actor actor, UUID branchId, UUID itemId, BranchItem in) {
        actor.requireBranch(branchId);
        return transactions.in(actor.tenant(), () -> {
            items.findByIdAndArchivedAtIsNull(itemId).orElseThrow(ApiException::notFound);
            boolean before = jdbc.sql("SELECT is_available AND (sold_out_until IS NULL OR sold_out_until <= now()) FROM branch_menu_item WHERE tenant_id = current_tenant() AND branch_id = ? AND menu_item_id = ?")
                    .param(branchId).param(itemId).query(Boolean.class).optional().orElse(true);
            boolean now = in.available() && (in.soldOutUntil() == null || !in.soldOutUntil().isAfter(clock.instant()));
            jdbc.sql("""
                    INSERT INTO branch_menu_item (tenant_id, branch_id, menu_item_id, price_paise, is_available, sold_out_until) VALUES (:tenant, :branch, :item, :price::bigint, :available, :until::timestamptz)
                    ON CONFLICT (tenant_id, branch_id, menu_item_id) DO UPDATE SET price_paise = EXCLUDED.price_paise, is_available = EXCLUDED.is_available, sold_out_until = EXCLUDED.sold_out_until""")
                    .param("tenant", actor.tenantId()).param("branch", branchId).param("item", itemId).param("price", in.price()).param("available", in.available())
                    .param("until", in.soldOutUntil() == null ? null : Timestamp.from(in.soldOutUntil())).update();
            changed(actor, itemId);
            if (before != now) {
                events.publishEvent(new BranchItemChanged(actor.tenantId(), branchId, itemId, now));
            }
            return new BranchItem(itemId, in.price(), in.available(), in.soldOutUntil());
        });
    }

    void changed(Actor actor, UUID what) {
        outbox.publish(jdbc, "menu.events", "MenuChanged", actor.tenantId(), actor.tenantId(), Map.of("changed", what));
    }

    private Item reload(UUID id) {
        items.flush();
        Item found = reader.items().stream().filter(i -> i.id().equals(id)).findFirst().orElseThrow();
        // JPA still holds the version from before the direct update above.
        int version = jdbc.sql("SELECT version FROM menu_item WHERE id = ?").param(id).query(Integer.class).single();
        return new Item(found.id(), found.categoryId(), found.name(), found.description(), found.imageUrl(), found.diet(), found.allergens(), found.price(), found.taxCode(), found.visible(),
                found.variants(), found.addonGroups(), found.combo(), found.schedules(), version);
    }

    private static Category view(Entities.Category c) {
        return new Category(c.id, c.name, c.position, c.visible);
    }
}
