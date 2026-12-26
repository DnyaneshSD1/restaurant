package com.platform.common.security;

import com.platform.common.web.ApiResponse;
import com.platform.common.web.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import tools.jackson.databind.ObjectMapper;

/** Everything is closed unless listed here. Permissions are checked on each controller method. */
@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties(SecurityProperties.class)
class SecurityConfig {
    private static final String API = "/api/v1";
    /** These prove who is calling by their own means: a code, a password, a link or the refresh token. */
    private static final Set<String> PUBLIC = Set.of("/auth/codes", "/auth/codes/verify", "/auth/email", "/auth/staff", "/auth/mfa",
            "/auth/refresh", "/auth/sign-out", "/auth/password-reset", "/auth/password-reset/confirm", "/invitations/accept");

    static boolean isPublic(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith(API) && (PUBLIC.contains(path.substring(API.length()))
                || "GET".equals(request.getMethod()) && (path.matches(API + "/qr/[\\w-]{1,64}") || path.equals(API + "/live") || path.equals(API + "/plans")
                        || path.matches(API + "/public/restaurants(/[^/]{1,80}(/menu|/reviews)?)?"))
                // Webhooks prove themselves with the provider's signature, checked by their controllers.
                || "POST".equals(request.getMethod()) && (path.equals(API + "/webhooks/platform/razorpay") || path.matches(API + "/webhooks/(razorpay|borzo|delivery)/[\\w-]{22,64}")));
    }

    /**
     * Metrics are open only on the management port, which deployed environments keep off the load balancer; on the
     * API's own port they need a signed-in caller like everything else, so nothing about the platform leaks publicly.
     */
    static boolean isMetricsScrape(HttpServletRequest request, Integer managementPort) {
        return managementPort != null && managementPort > 0 && request.getLocalPort() == managementPort && "/actuator/prometheus".equals(request.getRequestURI());
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http, ObjectMapper json, AccessTokens tokens, RevokedSessions revoked, SecurityProperties properties,
                            @Value("${management.server.port:#{null}}") Integer managementPort) throws Exception {
        return http
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/health/**").permitAll()
                        .requestMatchers(r -> isMetricsScrape(r, managementPort)).permitAll()
                        .requestMatchers(SecurityConfig::isPublic).permitAll()
                        .requestMatchers(API + "/auth/experience").authenticated()
                        .requestMatchers(API + "/me/mfa", API + "/me/mfa/confirm").hasAnyAuthority("ACCESS_USER", "ACCESS_MFA_SETUP")
                        .requestMatchers(API + "/admin/**").hasAuthority("ACCESS_PLATFORM")
                        .anyRequest().hasAuthority("ACCESS_USER"))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.disable()) // replaced by CookieCsrfFilter, which needs no server session
                .oauth2ResourceServer(o -> o
                        .bearerTokenResolver(new TokenResolver(properties))
                        .authenticationEntryPoint((req, res, ex) -> write(res, json, ErrorCode.UNAUTHENTICATED, "Please sign in."))
                        .jwt(j -> j.decoder(tokens.decoder()).jwtAuthenticationConverter(jwt -> {
                            Actor actor = AccessTokens.read(jwt);
                            if (revoked.contains(actor.sessionId())) {
                                throw new InvalidBearerTokenException("Session ended");
                            }
                            return new ActorAuthentication(actor);
                        })))
                .addFilterBefore(new CookieCsrfFilter(properties), AuthorizationFilter.class)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> write(res, json, ErrorCode.UNAUTHENTICATED, "Please sign in."))
                        .accessDeniedHandler((req, res, ex) -> write(res, json, ErrorCode.FORBIDDEN, "You do not have permission to do this.")))
                .build();
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Stops Spring Boot from creating a default user with a logged password. */
    @Bean
    UserDetailsService noDefaultUser() {
        return username -> {
            throw new UsernameNotFoundException("Not used");
        };
    }

    private static void write(HttpServletResponse res, ObjectMapper json, ErrorCode code, String message) throws IOException {
        res.setStatus(code.status());
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding("UTF-8");
        res.getWriter().write(json.writeValueAsString(ApiResponse.problem(code, message, null, null)));
    }
}
