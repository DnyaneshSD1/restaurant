package com.platform.authentication;

import com.platform.common.security.RateLimiter;
import com.platform.common.security.Secrets;
import com.platform.common.security.SecurityProperties;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.stream.Stream;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Authenticator apps and recovery codes. */
@Service
class TwoStep {
    record Setup(String secret, String otpauthUri) {}

    private record Factor(UUID id, byte[] secret) {}

    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;
    private final RateLimiter limits;
    private final Clock clock;
    private final SecretKeySpec key;

    TwoStep(JdbcClient jdbc, StringRedisTemplate redis, RateLimiter limits, Clock clock, SecurityProperties properties) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.limits = limits;
        this.clock = clock;
        this.key = new SecretKeySpec(Secrets.sha256(properties.dataKey()), "AES");
    }

    boolean enabled(UUID userId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM mfa_factor WHERE user_id = ? AND kind = 'TOTP' AND confirmed_at IS NOT NULL)").param(userId).query(Boolean.class).single();
    }

    @Transactional
    public Setup start(UUID userId, String account) {
        if (enabled(userId)) {
            throw new ApiException(ErrorCode.CONFLICT, "Two-step sign-in is already on.");
        }
        byte[] secret = Secrets.bytes(20);
        jdbc.sql("DELETE FROM mfa_factor WHERE user_id = ?").param(userId).update();
        jdbc.sql("INSERT INTO mfa_factor (user_id, kind, secret_encrypted) VALUES (?, 'TOTP', ?)").param(userId).param(encrypt(secret)).update();
        String text = Totp.base32(secret);
        return new Setup(text, "otpauth://totp/Restaurant%20platform:" + URLEncoder.encode(account, StandardCharsets.UTF_8).replace("+", "%20")
                + "?secret=" + text + "&issuer=Restaurant%20platform");
    }

    @Transactional
    public List<String> confirm(UUID userId, String code) {
        limits.check("mfa", userId.toString(), 10, Duration.ofMinutes(15));
        Factor factor = totp(userId, false);
        if (factor == null) {
            throw new ApiException(ErrorCode.CONFLICT, "Start setting up two-step sign-in again.");
        }
        if (!fresh(userId, factor, code)) {
            throw wrong();
        }
        jdbc.sql("UPDATE mfa_factor SET confirmed_at = now() WHERE id = ?").param(factor.id()).update();
        List<String> codes = Stream.generate(TwoStep::recoveryCode).limit(8).toList();
        codes.forEach(c -> jdbc.sql("INSERT INTO mfa_factor (user_id, kind, secret_encrypted, confirmed_at) VALUES (?, 'RECOVERY_CODE', ?, now())")
                .param(userId).param(Secrets.sha256(c)).update());
        return codes;
    }

    void check(UUID userId, String code) {
        limits.check("mfa", userId.toString(), 10, Duration.ofMinutes(15));
        String typed = code.strip().toLowerCase();
        Factor factor = totp(userId, true);
        boolean right = factor != null && (typed.matches("\\d{6}") ? fresh(userId, factor, typed)
                : jdbc.sql("UPDATE mfa_factor SET used_at = now() WHERE user_id = ? AND kind = 'RECOVERY_CODE' AND secret_encrypted = ? AND used_at IS NULL")
                        .param(userId).param(Secrets.sha256(typed)).update() == 1);
        if (!right) {
            throw wrong();
        }
        limits.clear("mfa", userId.toString());
    }

    void stop(UUID userId, String code) {
        check(userId, code);
        jdbc.sql("DELETE FROM mfa_factor WHERE user_id = ?").param(userId).update();
    }

    private Factor totp(UUID userId, boolean confirmed) {
        return jdbc.sql("SELECT id, secret_encrypted FROM mfa_factor WHERE user_id = ? AND kind = 'TOTP' AND (confirmed_at IS NOT NULL) = ?")
                .param(userId).param(confirmed).query((r, n) -> new Factor(r.getObject(1, UUID.class), decrypt(r.getBytes(2)))).optional().orElse(null);
    }

    /** Each code works once, so one seen over a shoulder is useless. */
    private boolean fresh(UUID userId, Factor factor, String code) {
        OptionalLong step = Totp.match(factor.secret(), code, clock.instant());
        return step.isPresent() && Boolean.TRUE.equals(
                redis.opsForValue().setIfAbsent("totp:" + userId + ":" + factor.id() + ":" + step.getAsLong(), "1", Duration.ofMinutes(3)));
    }

    private static ApiException wrong() {
        return ApiException.field("code", "That code is not right. Try the newest one.");
    }

    private static String recoveryCode() {
        String text = Totp.base32(Secrets.bytes(10)).toLowerCase();
        return String.join("-", text.substring(0, 4), text.substring(4, 8), text.substring(8, 12), text.substring(12, 16));
    }

    private byte[] encrypt(byte[] plain) {
        byte[] iv = Secrets.bytes(12);
        byte[] sealed = cipher(Cipher.ENCRYPT_MODE, iv, plain);
        byte[] out = Arrays.copyOf(iv, 12 + sealed.length);
        System.arraycopy(sealed, 0, out, 12, sealed.length);
        return out;
    }

    private byte[] decrypt(byte[] stored) {
        return cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(stored, 12), Arrays.copyOfRange(stored, 12, stored.length));
    }

    private byte[] cipher(int mode, byte[] iv, byte[] data) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, key, new GCMParameterSpec(128, iv));
            return c.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not read an authenticator secret", e);
        }
    }
}
