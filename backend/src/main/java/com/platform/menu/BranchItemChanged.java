package com.platform.menu;

import java.util.UUID;

/** Published inside the change's transaction when a dish is sold out or back at a branch, for delivery apps. */
public record BranchItemChanged(UUID tenantId, UUID branchId, UUID menuItemId, boolean available) {}
