package com.platform.inventory;

import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.inventory.InventoryData.Ingredient;
import com.platform.inventory.InventoryData.Line;
import com.platform.inventory.InventoryData.Recipe;
import com.platform.menu.MenuReader;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Ingredients and the recipes that say how much of each a dish uses. */
@Service
class Ingredients {
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final MenuReader menu;
    private final AuditLog audit;

    Ingredients(JdbcClient jdbc, TenantTransactions transactions, MenuReader menu, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.menu = menu;
        this.audit = audit;
    }

    List<Ingredient> all(Actor actor) {
        return transactions.in(actor.tenant(), () -> jdbc.sql("SELECT id, name, base_unit, archived_at IS NOT NULL FROM ingredient WHERE tenant_id = current_tenant() ORDER BY archived_at IS NOT NULL, lower(name), id")
                .query((r, n) -> new Ingredient(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getBoolean(4))).list());
    }

    Ingredient create(Actor actor, Ingredient in) {
        return transactions.in(actor.tenant(), () -> {
            String name = in.name().strip();
            unique(name, null);
            UUID id = jdbc.sql("INSERT INTO ingredient (tenant_id, name, base_unit) VALUES (?, ?, ?) RETURNING id").param(actor.tenantId()).param(name).param(in.baseUnit()).query(UUID.class).single();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Added an ingredient", "ingredient", id, null, Map.of("name", name, "unit", in.baseUnit()), null));
            return new Ingredient(id, name, in.baseUnit(), false);
        });
    }

    Ingredient update(Actor actor, UUID id, Ingredient in) {
        return transactions.in(actor.tenant(), () -> {
            String[] now = jdbc.sql("SELECT name, base_unit FROM ingredient WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id)
                    .query((r, n) -> new String[] {r.getString(1), r.getString(2)}).optional().orElseThrow(ApiException::notFound);
            String name = in.name().strip();
            unique(name, id);
            if (!now[1].equals(in.baseUnit())) {
                boolean used = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM stock_movement WHERE tenant_id = current_tenant() AND ingredient_id = :id)
                            OR EXISTS (SELECT 1 FROM recipe_line WHERE tenant_id = current_tenant() AND ingredient_id = :id)""").param("id", id).query(Boolean.class).single();
                if (used) {
                    throw ApiException.field("baseUnit", "Stock and recipes already count " + now[0] + " this way. Add a new ingredient instead.");
                }
            }
            boolean archived = Boolean.TRUE.equals(in.archived());
            jdbc.sql("UPDATE ingredient SET name = ?, base_unit = ?, archived_at = CASE WHEN ? THEN coalesce(archived_at, now()) END WHERE tenant_id = current_tenant() AND id = ?")
                    .param(name).param(in.baseUnit()).param(archived).param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Changed an ingredient", "ingredient", id, Map.of("name", now[0]), Map.of("name", name, "archived", archived), null));
            return new Ingredient(id, name, in.baseUnit(), archived);
        });
    }

    private void unique(String name, UUID except) {
        boolean taken = jdbc.sql("SELECT EXISTS (SELECT 1 FROM ingredient WHERE tenant_id = current_tenant() AND lower(name) = lower(?) AND id IS DISTINCT FROM ?::uuid)")
                .param(name).param(except).query(Boolean.class).single();
        if (taken) {
            throw ApiException.field("name", "There is already an ingredient called " + name + ".");
        }
    }

    /** One recipe for the dish, and one for each size that has its own. Amounts come back in base units. */
    List<Recipe> recipes(Actor actor, UUID itemId) {
        return transactions.in(actor.tenant(), () -> {
            MenuReader.Shape dish = menu.shape(itemId).orElseThrow(ApiException::notFound);
            List<Recipe> out = new ArrayList<>();
            jdbc.sql("SELECT id, variant_id FROM recipe WHERE tenant_id = current_tenant() AND menu_item_id = ? ORDER BY variant_id NULLS FIRST").param(itemId).query(r -> {
                UUID variant = r.getObject(2, UUID.class);
                out.add(new Recipe(variant, variant == null ? null : dish.variants().get(variant), lines(r.getObject(1, UUID.class))));
            });
            return out.stream().filter(x -> !x.lines().isEmpty()).toList();
        });
    }

    Recipe saveRecipe(Actor actor, UUID itemId, Recipe in) {
        return transactions.in(actor.tenant(), () -> {
            MenuReader.Shape dish = menu.shape(itemId).orElseThrow(ApiException::notFound);
            if (in.variantId() != null && !dish.variants().containsKey(in.variantId())) {
                throw ApiException.field("variantId", dish.name() + " has no such size.");
            }
            Set<UUID> seen = new HashSet<>();
            List<Line> base = new ArrayList<>();
            for (int i = 0; i < in.lines().size(); i++) {
                Line l = in.lines().get(i);
                String field = "lines[" + i + "].";
                String[] ing = jdbc.sql("SELECT name, base_unit, archived_at IS NOT NULL FROM ingredient WHERE tenant_id = current_tenant() AND id = ?").param(l.ingredientId())
                        .query((r, n) -> new String[] {r.getString(1), r.getString(2), String.valueOf(r.getBoolean(3))}).optional()
                        .orElseThrow(() -> ApiException.field(field + "ingredientId", "Choose an ingredient from the list."));
                if (Boolean.parseBoolean(ing[2])) {
                    throw ApiException.field(field + "ingredientId", ing[0] + " is archived.");
                }
                if (!seen.add(l.ingredientId())) {
                    throw ApiException.field(field + "ingredientId", ing[0] + " is listed twice. Add the amounts together.");
                }
                base.add(new Line(l.ingredientId(), ing[0], Units.toBase(l.quantity(), l.unit(), ing[1], field + "unit", ing[0]), ing[1]));
            }
            UUID recipe = jdbc.sql("""
                    INSERT INTO recipe (tenant_id, menu_item_id, variant_id) VALUES (?, ?, ?::uuid)
                    ON CONFLICT (tenant_id, menu_item_id, variant_id) DO UPDATE SET menu_item_id = EXCLUDED.menu_item_id RETURNING id""")
                    .param(actor.tenantId()).param(itemId).param(in.variantId()).query(UUID.class).single();
            jdbc.sql("DELETE FROM recipe_line WHERE tenant_id = current_tenant() AND recipe_id = ?").param(recipe).update();
            for (Line l : base) {
                jdbc.sql("INSERT INTO recipe_line (tenant_id, recipe_id, ingredient_id, quantity) VALUES (?, ?, ?, ?)").param(actor.tenantId()).param(recipe).param(l.ingredientId()).param(l.quantity()).update();
            }
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, base.isEmpty() ? "Removed a recipe" : "Set a recipe", "menu_item", itemId, null,
                    Map.of("dish", dish.name(), "size", in.variantId() == null ? "all sizes" : dish.variants().get(in.variantId()), "ingredients", base.size()), null));
            return new Recipe(in.variantId(), in.variantId() == null ? null : dish.variants().get(in.variantId()), lines(recipe));
        });
    }

    private List<Line> lines(UUID recipe) {
        return jdbc.sql("""
                SELECT l.ingredient_id, i.name, l.quantity, i.base_unit FROM recipe_line l JOIN ingredient i ON i.tenant_id = l.tenant_id AND i.id = l.ingredient_id
                 WHERE l.tenant_id = current_tenant() AND l.recipe_id = ? ORDER BY i.name""").param(recipe)
                .query((r, n) -> new Line(r.getObject(1, UUID.class), r.getString(2), Stocks.plain(r.getBigDecimal(3)), r.getString(4))).list();
    }

    static BigDecimal plain(BigDecimal b) {
        return b == null ? null : b.stripTrailingZeros();
    }
}
