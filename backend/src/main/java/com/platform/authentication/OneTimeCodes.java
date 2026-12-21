package com.platform.authentication;

import com.platform.common.security.RateLimiter;
import com.platform.common.security.Secrets;
import com.platform.common.security.SecurityProperties;
import com.platform.common.web.ApiException;
import com.platform.notification.Messages;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Codes sent by SMS. Redis holds only a keyed fingerprint, for a few minutes. */
@Service
class OneTimeCodes {
    static final int RESEND_SECONDS = 30;
    // Checks, counts and deletes in one step, so parallel guesses cannot exceed the limit.
    private static final DefaultRedisScript<Long> TRY = new DefaultRedisScript<>("""
            local saved = redis.call('GET', KEYS[1])
            if not saved then return 0 end
            if saved == ARGV[1] then redis.call('DEL', KEYS[1], KEYS[2]) return 1 end
            if redis.call('INCR', KEYS[2]) >= tonumber(ARGV[2]) then redis.call('DEL', KEYS[1], KEYS[2]) end
            return 0""", Long.class);
    private final StringRedisTemplate redis;
    private final RateLimiter limits;
    private final Messages messages;
    private final SecurityProperties properties;
    private final JdbcClient jdbc;

    OneTimeCodes(StringRedisTemplate redis, RateLimiter limits, Messages messages, SecurityProperties properties, JdbcClient jdbc) {
        this.redis = redis;
        this.limits = limits;
        this.messages = messages;
        this.properties = properties;
        this.jdbc = jdbc;
    }

    /** Returns how many seconds the code lasts. */
    int send(String phone, String ip) {
        // Generous, because every guest on a restaurant's Wi-Fi has the same address. Each number has its own tight limit.
        limits.check("code-ip", ip, 300, Duration.ofHours(1));
        limits.check("code-pause", phone, 1, Duration.ofSeconds(RESEND_SECONDS));
        limits.check("code-phone", phone, 6, Duration.ofHours(1));
        int seconds = setting("otp.ttl_seconds");
        String code = Secrets.sixDigits();
        Duration life = Duration.ofSeconds(seconds);
        redis.opsForValue().set("code:" + phone, fingerprint(phone, code), life);
        redis.opsForValue().set("code-tries:" + phone, "0", life);
        messages.sms("auth.code", phone, Map.of("code", code));
        return seconds;
    }

    void verify(String phone, String code, String ip) {
        limits.check("verify-ip", ip, 600, Duration.ofHours(1));
        Long right = redis.execute(TRY, List.of("code:" + phone, "code-tries:" + phone), fingerprint(phone, code), String.valueOf(setting("otp.max_attempts")));
        if (right == null || right != 1) {
            throw ApiException.field("code", "That code is wrong or has expired.");
        }
    }

    private int setting(String key) {
        return jdbc.sql("SELECT (value #>> '{}')::int FROM platform_setting WHERE key = ?").param(key).query(Integer.class).single();
    }

    /** Six digits are easy to guess from a plain hash, so the fingerprint needs our key too. */
    private String fingerprint(String phone, String code) {
        return Secrets.hmac(properties.jwtKey(), "code:" + phone + ":" + code);
    }
}
