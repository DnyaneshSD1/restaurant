package com.platform.authentication;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Set;
import java.util.UUID;

/** One place a person may go: their customer view, one restaurant, or the Super Admin portal. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Experience(String kind, UUID tenantId, String restaurantName, String role, String homeScreen,
                         @JsonIgnore Set<String> permissions, @JsonIgnore boolean allBranches, @JsonIgnore Set<UUID> branchIds) {
    static final Experience CUSTOMER = new Experience("CUSTOMER", null, null, null, "CUSTOMER", Set.of(), false, Set.of());
    static final Experience PLATFORM = new Experience("PLATFORM", null, null, null, "PLATFORM", Set.of(), false, Set.of());

    public static Experience staff(UUID tenantId, String restaurant, String role, String home, Set<String> permissions, boolean allBranches, Set<UUID> branches) {
        return new Experience("STAFF", tenantId, restaurant, role, home, permissions, allBranches, branches);
    }
}
