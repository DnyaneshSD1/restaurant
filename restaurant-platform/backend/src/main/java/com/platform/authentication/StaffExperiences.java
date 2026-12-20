package com.platform.authentication;

import java.util.List;
import java.util.UUID;

/** Implemented by the employee module, so sign-in does not need to know about jobs. */
public interface StaffExperiences {
    List<Experience> of(UUID userId);
}
