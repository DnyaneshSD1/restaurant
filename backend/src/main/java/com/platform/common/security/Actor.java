package com.platform.common.security;

import com.platform.common.database.TenantContext;
import com.platform.common.web.ApiException;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** The verified caller. Everything here comes from the signed access token, never from the request. */
public record Actor(UUID userId, UUID sessionId, Kind kind, UUID tenantId, String restaurantName, String role,
                    String homeScreen, Set<String> permissions, boolean allBranches, Set<UUID> branchIds) {

    /** CHOOSING and MFA_SETUP are half-way states that can only finish signing in. */
    public enum Kind { CUSTOMER, STAFF, PLATFORM, CHOOSING, MFA_SETUP }

    public static Actor current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof ActorAuthentication a) {
            return a.getPrincipal();
        }
        throw new AccessDeniedException("No signed-in caller");
    }

    /** For work inside the caller's own restaurant. */
    public TenantContext tenant() {
        if (kind != Kind.STAFF || tenantId == null) {
            throw new AccessDeniedException("Not acting for a restaurant");
        }
        return new TenantContext(tenantId, userId);
    }

    public boolean can(String permission) {
        return permissions.contains(permission);
    }

    public boolean worksAt(UUID branchId) {
        return allBranches || branchIds.contains(branchId);
    }

    /** Another branch looks the same as one that does not exist. */
    public void requireBranch(UUID branchId) {
        if (!worksAt(branchId)) {
            throw ApiException.notFound();
        }
    }

    /** For work on the caller's own records, across restaurants. */
    public TenantContext self() {
        return TenantContext.user(userId);
    }
}
