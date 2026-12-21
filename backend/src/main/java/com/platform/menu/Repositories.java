package com.platform.menu;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface CategoryRepository extends JpaRepository<Entities.Category, UUID> {
    List<Entities.Category> findAllByOrderByPositionAscNameAsc();
}

interface ItemRepository extends JpaRepository<Entities.Item, UUID> {
    List<Entities.Item> findByArchivedAtIsNullOrderByNameAsc();

    Optional<Entities.Item> findByIdAndArchivedAtIsNull(UUID id);
}

interface VariantRepository extends JpaRepository<Entities.Variant, UUID> {
    List<Entities.Variant> findByArchivedAtIsNullOrderByPositionAsc();

    List<Entities.Variant> findByItemIdAndArchivedAtIsNull(UUID itemId);
}

interface GroupRepository extends JpaRepository<Entities.Group, UUID> {
    List<Entities.Group> findAllByOrderByNameAsc();
}

interface AddonRepository extends JpaRepository<Entities.Addon, UUID> {
    List<Entities.Addon> findAllByOrderByPositionAsc();

    List<Entities.Addon> findByGroupId(UUID groupId);
}
