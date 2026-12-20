package com.platform.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Browsers attach cookies to requests that other sites start, so a change made with a cookie must also
 * carry a token that only our own pages can read. Calls with an Authorization header are not at risk.
 */
class CookieCsrfFilter extends OncePerRequestFilter {
    private static final Set<String> READ_ONLY = Set.of("GET", "HEAD", "OPTIONS");
    private final SecurityProperties properties;

    CookieCsrfFilter(SecurityProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!READ_ONLY.contains(request.getMethod()) && request.getAttribute(TokenResolver.FROM_COOKIE) != null
                && SecurityContextHolder.getContext().getAuthentication() instanceof ActorAuthentication a
                && !Secrets.same(properties.csrfToken(a.getPrincipal().sessionId()), request.getHeader("X-CSRF-Token"))) {
            throw new AccessDeniedException("Missing or wrong CSRF token");
        }
        chain.doFilter(request, response);
    }
}
