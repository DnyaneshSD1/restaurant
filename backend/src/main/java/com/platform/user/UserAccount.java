package com.platform.user;

import java.util.UUID;

public record UserAccount(UUID id, String phone, String email, boolean emailVerified, String fullName, boolean platformAdmin, String theme, boolean active) {}
