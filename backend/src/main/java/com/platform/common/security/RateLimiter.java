package com.platform.common.security;

import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** Counts attempts in a fixed window, shared by every application node. */
@Component
public class RateLimiter {
    // One script, so a crash cannot leave a counter that never expires.
    private static final DefaultRedisScript<Long> COUNT = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return n""", Long.class);
    private final StringRedisTemplate redis;

    RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void check(String what, String who, int allowed, Duration window) {
        Long count = redis.execute(COUNT, List.of("rate:" + what + ":" + who), String.valueOf(window.toMillis()));
        if (count != null && count > allowed) {
            throw new ApiException(ErrorCode.TOO_MANY_ATTEMPTS, "Too many attempts. Please wait a few minutes and try again.");
        }
    }

    public void clear(String what, String who) {
        redis.delete("rate:" + what + ":" + who);
    }
}
