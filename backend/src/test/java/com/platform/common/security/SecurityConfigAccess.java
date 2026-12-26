package com.platform.common.security;

import jakarta.servlet.http.HttpServletRequest;

/** Lets tests outside this package check which requests may read metrics. */
public final class SecurityConfigAccess {
    private SecurityConfigAccess() {}

    public static boolean metricsScrape(HttpServletRequest request, Integer managementPort) {
        return SecurityConfig.isMetricsScrape(request, managementPort);
    }
}
