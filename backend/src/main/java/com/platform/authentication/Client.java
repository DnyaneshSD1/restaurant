package com.platform.authentication;

import jakarta.servlet.http.HttpServletRequest;

/** Where a request comes from. The IP is set by our own proxy, which replaces any value the caller sends. */
public record Client(String ip, String device, boolean app) {
    public static Client of(HttpServletRequest request) {
        String agent = request.getHeader("User-Agent");
        return new Client(request.getRemoteAddr(), device(agent == null ? "" : agent), "app".equals(request.getHeader("X-Client")));
    }

    static String device(String agent) {
        if (agent.startsWith("RestaurantPlatform/")) {
            return agent.contains("iOS") ? "iPhone app" : "Android app";
        }
        String browser = agent.contains("Edg/") ? "Edge" : agent.contains("Firefox/") ? "Firefox" : agent.contains("Chrome/") ? "Chrome"
                : agent.contains("Safari/") ? "Safari" : "Browser";
        String system = agent.contains("Android") ? "Android" : agent.contains("iPhone") || agent.contains("iPad") ? "iOS" : agent.contains("Windows") ? "Windows"
                : agent.contains("Mac OS") ? "Mac" : agent.contains("Linux") ? "Linux" : "an unknown device";
        return browser + " on " + system;
    }
}
