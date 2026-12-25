package com.platform.storefront;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.menu.MenuReader;
import com.platform.menu.PublicMenu;
import com.platform.restaurant.Branches;
import com.platform.restaurant.Restaurants;
import com.platform.subscription.Entitlements;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * A restaurant's public face, found by its link: the restaurant, its open branches, its menu and its reviews. A link names
 * exactly one restaurant, and nothing here reads across restaurants except discovery, which stays off until allowed.
 */
@Service
class Storefront {
    record Branch(UUID id, String name, String line1, String city, String pinCode, boolean open, boolean takeaway, boolean delivery) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Page(String slug, String name, String logoUrl, List<String> cuisines, BigDecimal rating, int ratingCount, List<Branch> branches, boolean payOnline) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Review(UUID id, int rating, String body, String authorName, Instant createdAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Listed(String slug, String name, String city, List<String> cuisines, String logoUrl, BigDecimal rating, int ratingCount, boolean open, Integer distanceMetres) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Restaurants restaurants;
    private final Branches branches;
    private final MenuReader menu;
    private final Entitlements entitlements;
    private final com.platform.common.storage.Pictures pictures;

    Storefront(JdbcClient jdbc, TenantTransactions transactions, Restaurants restaurants, Branches branches, MenuReader menu, Entitlements entitlements,
               com.platform.common.storage.Pictures pictures) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.restaurants = restaurants;
        this.branches = branches;
        this.menu = menu;
        this.entitlements = entitlements;
        this.pictures = pictures;
    }

    Page page(String slug) {
        UUID tenant = tenant(slug);
        return transactions.in(new TenantContext(tenant, null), () -> {
            Restaurants.Profile p = restaurants.profile(tenant);
            boolean delivers = entitlements.includes(jdbc, tenant, "delivery.own");
            List<Branch> list = jdbc.sql("""
                    SELECT b.id, b.name, b.line1, b.city, b.pin_code, b.status = 'OPEN' AS open,
                           EXISTS (SELECT 1 FROM delivery_zone z WHERE z.tenant_id = b.tenant_id AND z.branch_id = b.id AND z.is_active) AS zones
                      FROM branch b WHERE b.tenant_id = current_tenant() AND b.status IN ('OPEN','PAUSED') ORDER BY b.name""")
                    .query((r, n) -> new Branch(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getBoolean(6), true, delivers && r.getBoolean(7)))
                    .list();
            record Stars(BigDecimal rating, int count) {}
            Stars s = jdbc.sql("SELECT round(avg(rating), 1) AS rating, count(*)::int AS count FROM review WHERE tenant_id = current_tenant() AND status = 'PUBLISHED'").query(Stars.class).single();
            boolean online = entitlements.includes(jdbc, tenant, "payments.online")
                    && jdbc.sql("SELECT count(*) FROM gateway_account WHERE tenant_id = current_tenant() AND status = 'ACTIVE'").query(Long.class).single() > 0;
            return new Page(p.slug(), p.name(), p.logoUrl(), p.cuisines(), s.rating(), s.count(), list, online);
        });
    }

    PublicMenu menu(String slug, UUID branchId) {
        UUID tenant = tenant(slug);
        return transactions.in(new TenantContext(tenant, null), () -> {
            if (jdbc.sql("SELECT count(*) FROM branch WHERE tenant_id = current_tenant() AND id = ?").param(branchId).query(Long.class).single() == 0) {
                throw ApiException.notFound();
            }
            Branches.Trading b = branches.trading(jdbc, branchId);
            return new PublicMenu(restaurants.profile(tenant), branchId, menu.publicMenu(branchId, b.zone()));
        });
    }

    List<Review> reviews(String slug, Instant before, UUID beforeId, int limit) {
        UUID tenant = tenant(slug);
        return transactions.in(new TenantContext(tenant, null), () -> jdbc.sql("""
                SELECT r.id, r.rating, r.body, nullif(split_part(coalesce(c.display_name, ''), ' ', 1), ''), r.created_at FROM review r
                  JOIN customer c ON c.tenant_id = r.tenant_id AND c.id = r.customer_id
                 WHERE r.tenant_id = current_tenant() AND r.status = 'PUBLISHED' AND (r.created_at, r.id) < (?, ?) ORDER BY r.created_at DESC, r.id DESC LIMIT ?""")
                .param(Timestamp.from(before)).param(beforeId).param(limit + 1)
                .query((r, n) -> new Review(r.getObject(1, UUID.class), r.getInt(2), r.getString(3), r.getString(4), r.getObject(5, OffsetDateTime.class).toInstant())).list());
    }

    /** Off until the discovery flag is turned on, after the CA's opinion on decision 1. */
    List<Listed> discover(String query, String city, String cuisine, BigDecimal lat, BigDecimal lng, String after, int limit) {
        boolean on = jdbc.sql("SELECT coalesce((SELECT enabled FROM feature_flag WHERE key = 'discovery'), false)").query(Boolean.class).single();
        if (!on) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Finding restaurants is not available yet. Open a restaurant's own link or scan its code.");
        }
        if ((lat == null) != (lng == null)) {
            throw ApiException.field("lat", "Give both a latitude and a longitude, or neither.");
        }
        return jdbc.sql("SELECT * FROM public_restaurants(?, ?, ?, ?, ?, ?, ?)").param(blank(query)).param(blank(city)).param(blank(cuisine)).param(lat).param(lng).param(after).param(limit + 1)
                .query((r, n) -> new Listed(r.getString("slug"), r.getString("name"), r.getString("city"), List.of((String[]) r.getArray("cuisines").getArray()), pictures.url(r.getString("logo_key")),
                        r.getBigDecimal("rating"), r.getInt("rating_count"), true, (Integer) r.getObject("distance_metres"))).list();
    }

    private UUID tenant(String slug) {
        if (slug == null || !slug.matches("[a-z0-9]+(-[a-z0-9]+)*") || slug.length() > 60) {
            throw ApiException.notFound();
        }
        return jdbc.sql("SELECT tenant_id FROM resolve_slug(?)").param(slug).query(UUID.class).optional()
                .filter(t -> transactions.in(new TenantContext(t, null), () -> entitlements.includes(jdbc, t, "orders.core")))
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "There is no restaurant at this address."));
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
