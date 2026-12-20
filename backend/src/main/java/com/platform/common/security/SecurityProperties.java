package com.platform.common.security;

import java.nio.charset.StandardCharsets;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param jwtSecret     signs access tokens and CSRF tokens; at least 32 bytes
 * @param dataKey       encrypts authenticator secrets; at least 32 characters
 * @param secureCookies false only for local HTTP
 */
@ConfigurationProperties("platform.security")
public record SecurityProperties(String jwtSecret, String dataKey, boolean secureCookies) {
    public SecurityProperties {
        if (jwtSecret == null || jwtSecret.getBytes(StandardCharsets.UTF_8).length < 32 || dataKey == null || dataKey.length() < 32) {
            throw new IllegalArgumentException("JWT_SECRET and DATA_KEY must each be at least 32 characters");
        }
        if (jwtSecret.equals(dataKey)) {
            throw new IllegalArgumentException("JWT_SECRET and DATA_KEY must differ");
        }
    }

    public byte[] jwtKey() {
        return jwtSecret.getBytes(StandardCharsets.UTF_8);
    }

    /** The __Host- prefix makes browsers insist on HTTPS and refuse cookies set by a subdomain. */
    public String accessCookie() {
        return secureCookies ? "__Host-access" : "access";
    }

    public String refreshCookie() {
        return secureCookies ? "__Secure-refresh" : "refresh";
    }

    public String csrfToken(Object sessionId) {
        return Secrets.hmac(jwtKey(), "csrf:" + sessionId);
    }
}
