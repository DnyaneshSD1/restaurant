package com.platform.authentication;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record SignInResult(Next next, UUID mfaChallengeId, List<Experience> experiences, Experience experience,
                           String accessToken, String refreshToken, Integer expiresInSeconds, String csrfToken) {
    public enum Next { SIGNED_IN, MFA, MFA_SETUP, CHOOSE_EXPERIENCE }
}
