package com.platform.common.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/** Turns an Actor into a signed token and back. */
@Component
public class AccessTokens {
    public static final Duration LIFETIME = Duration.ofMinutes(10);
    private static final String ISSUER = "platform-api";
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final Clock clock;

    public AccessTokens(SecurityProperties properties, Clock clock) {
        SecretKey key = new SecretKeySpec(properties.jwtKey(), "HmacSHA256");
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        NimbusJwtDecoder d = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        d.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        this.decoder = d;
        this.clock = clock;
    }

    public JwtDecoder decoder() {
        return decoder;
    }

    public String issue(Actor a) {
        Instant now = clock.instant();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder().issuer(ISSUER).subject(a.userId().toString())
                .issuedAt(now).expiresAt(now.plus(LIFETIME))
                .claim("sid", a.sessionId().toString()).claim("kind", a.kind().name())
                .claim("all", a.allBranches()).claim("perms", List.copyOf(a.permissions()))
                .claim("branches", a.branchIds().stream().map(UUID::toString).toList());
        if (a.homeScreen() != null) {
            claims.claim("home", a.homeScreen());
        }
        if (a.tenantId() != null) {
            claims.claim("tid", a.tenantId().toString()).claim("restaurant", a.restaurantName()).claim("role", a.role());
        }
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims.build())).getTokenValue();
    }

    public static Actor read(Jwt t) {
        String tenant = t.getClaimAsString("tid");
        Set<UUID> branches = t.getClaimAsStringList("branches").stream().map(UUID::fromString).collect(Collectors.toSet());
        return new Actor(UUID.fromString(t.getSubject()), UUID.fromString(t.getClaimAsString("sid")),
                Actor.Kind.valueOf(t.getClaimAsString("kind")), tenant == null ? null : UUID.fromString(tenant),
                t.getClaimAsString("restaurant"), t.getClaimAsString("role"), t.getClaimAsString("home"),
                Set.copyOf(t.getClaimAsStringList("perms")), Boolean.TRUE.equals(t.getClaimAsBoolean("all")), branches);
    }
}
