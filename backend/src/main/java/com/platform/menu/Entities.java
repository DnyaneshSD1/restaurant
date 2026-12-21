package com.platform.menu;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Persistable;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * The menu as JPA entities. Each row belongs to the tenant of the current transaction: row-level security
 * checks it, so a repository can never load or save another restaurant's. Entities do not point at each
 * other; a whole menu is loaded with a fixed handful of queries, however long it is.
 */
final class Entities {
    private Entities() {}

    /** Ids are made here, so JPA has to be told which rows are new. */
    @MappedSuperclass
    abstract static class Row implements Persistable<UUID> {
        @Id UUID id = UUID.randomUUID();
        @Column(name = "tenant_id", updatable = false) UUID tenantId;
        @Transient private boolean stored;

        @Override
        public UUID getId() {
            return id;
        }

        @Override
        public boolean isNew() {
            return !stored;
        }

        @PostLoad
        @PostPersist
        void markStored() {
            stored = true;
        }
    }

    @Entity(name = "MenuCategory")
    @Table(name = "menu_category")
    static class Category extends Row {
        String name;
        int position;
        @Column(name = "is_visible") boolean visible = true;
    }

    @Entity(name = "MenuItem")
    @Table(name = "menu_item")
    static class Item extends Row {
        @Column(name = "category_id") UUID categoryId;
        String name;
        String description;
        @Column(name = "image_key") String imageKey;
        String diet;
        @JdbcTypeCode(SqlTypes.ARRAY) List<String> allergens = new ArrayList<>();
        @Column(name = "price_paise") long price;
        @Column(name = "tax_code") String taxCode;
        @Column(name = "is_combo") boolean combo;
        @Column(name = "is_visible") boolean visible = true;
        @Column(name = "archived_at") Instant archivedAt;
        @Version int version;
    }

    @Entity(name = "MenuItemVariant")
    @Table(name = "menu_item_variant")
    static class Variant extends Row {
        @Column(name = "menu_item_id", updatable = false) UUID itemId;
        String name;
        @Column(name = "price_paise") long price;
        short position;
        @Column(name = "archived_at") Instant archivedAt;
    }

    @Entity(name = "AddonGroup")
    @Table(name = "addon_group")
    static class Group extends Row {
        String name;
        @Column(name = "min_choices") short min;
        @Column(name = "max_choices") short max = 1;
    }

    @Entity(name = "Addon")
    @Table(name = "addon")
    static class Addon extends Row {
        @Column(name = "addon_group_id", updatable = false) UUID groupId;
        String name;
        @Column(name = "price_paise") long price;
        @Column(name = "is_available") boolean available = true;
        short position;
    }
}
