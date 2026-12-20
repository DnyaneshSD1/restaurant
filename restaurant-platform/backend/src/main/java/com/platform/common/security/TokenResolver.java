package com.platform.common.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.web.util.WebUtils;

/** Reads the token from the Authorization header (apps) or the cookie (browsers). */
class TokenResolver implements BearerTokenResolver {
    static final String FROM_COOKIE = TokenResolver.class.getName();
    private final DefaultBearerTokenResolver header = new DefaultBearerTokenResolver();
    private final String cookieName;

    TokenResolver(SecurityProperties properties) {
        this.cookieName = properties.accessCookie();
    }

    @Override
    public String resolve(HttpServletRequest request) {
        // An expired cookie must not stop someone from signing in again.
        if (SecurityConfig.isPublic(request)) {
            return null;
        }
        String token = header.resolve(request);
        if (token != null) {
            return token;
        }
        Cookie cookie = WebUtils.getCookie(request, cookieName);
        if (cookie == null || cookie.getValue().isBlank()) {
            return null;
        }
        request.setAttribute(FROM_COOKIE, true);
        return cookie.getValue();
    }
}
