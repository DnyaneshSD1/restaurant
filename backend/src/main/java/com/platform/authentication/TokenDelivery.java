package com.platform.authentication;

import com.platform.common.security.AccessTokens;
import com.platform.common.security.SecurityProperties;
import com.platform.common.web.ApiResponse;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.web.util.WebUtils;

/** Apps get tokens in the body, for the phone's keystore. Browsers get cookies that scripts cannot read. */
@Component
public class TokenDelivery {
    private static final String REFRESH_PATH = "/api/v1/auth";
    private final SecurityProperties properties;

    TokenDelivery(SecurityProperties properties) {
        this.properties = properties;
    }

    public ApiResponse<SignInResult> deliver(SignInResult r, Client client, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (client.app()) {
            return ApiResponse.ok("OK", r);
        }
        if (r.accessToken() != null) {
            cookie(response, properties.accessCookie(), r.accessToken(), "/", AccessTokens.LIFETIME);
        }
        if (r.refreshToken() != null) {
            cookie(response, properties.refreshCookie(), r.refreshToken(), REFRESH_PATH, Sessions.LIFETIME);
        }
        return ApiResponse.ok("OK", new SignInResult(r.next(), r.mfaChallengeId(), r.experiences(), r.experience(), null, null, r.expiresInSeconds(), r.csrfToken()));
    }

    String refreshToken(HttpServletRequest request, String fromBody) {
        if (fromBody != null) {
            return fromBody;
        }
        Cookie cookie = WebUtils.getCookie(request, properties.refreshCookie());
        return cookie == null ? null : cookie.getValue();
    }

    void clear(HttpServletResponse response) {
        cookie(response, properties.accessCookie(), "", "/", Duration.ZERO);
        cookie(response, properties.refreshCookie(), "", REFRESH_PATH, Duration.ZERO);
    }

    private void cookie(HttpServletResponse response, String name, String value, String path, Duration age) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(name, value).httpOnly(true).secure(properties.secureCookies())
                .sameSite("Strict").path(path).maxAge(age).build().toString());
    }
}
