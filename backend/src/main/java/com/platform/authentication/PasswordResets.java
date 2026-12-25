package com.platform.authentication;

import com.platform.common.security.RateLimiter;
import com.platform.common.security.Secrets;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.notification.Messages;
import com.platform.user.UserAccount;
import com.platform.user.Users;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class PasswordResets {
    private static final Duration LIFE = Duration.ofMinutes(30);
    private final StringRedisTemplate redis;
    private final Users users;
    private final Passwords passwords;
    private final Sessions sessions;
    private final Messages messages;
    private final RateLimiter limits;
    private final int perAddress;

    /** {@code perAddress}: resets asked from one IP address in an hour. 20 in production; the browser tests, which all come from one address, set more. */
    PasswordResets(StringRedisTemplate redis, Users users, Passwords passwords, Sessions sessions, Messages messages, RateLimiter limits,
                   @org.springframework.beans.factory.annotation.Value("${platform.security.resets-per-address-hour:20}") int perAddress) {
        this.perAddress = perAddress;
        this.redis = redis;
        this.users = users;
        this.passwords = passwords;
        this.sessions = sessions;
        this.messages = messages;
        this.limits = limits;
    }

    /** Says nothing about whether the address is known. Sending happens on another thread, so timing does not either. */
    void request(String email, String ip) {
        limits.check("reset-ip", ip, perAddress, Duration.ofHours(1));
        limits.check("reset", email, 5, Duration.ofHours(1));
        Thread.ofVirtual().name("password-reset").start(() -> users.findByEmail(email).filter(UserAccount::active).ifPresent(this::send));
    }

    public void send(UserAccount user) {
        String token = Secrets.token();
        redis.opsForValue().set(key(token), user.id().toString(), LIFE);
        Map<String, String> link = Map.of("link", messages.link("/reset-password", token));
        if (user.email() != null) {
            messages.email("auth.reset", user.email(), link);
        } else {
            messages.smsLink("auth.reset", user.phone(), link);
        }
    }

    void confirm(String token, String password) {
        Passwords.check("newPassword", password); // before the link is used up
        String userId = redis.opsForValue().getAndDelete(key(token));
        if (userId == null) {
            throw new ApiException(ErrorCode.CONFLICT, "This link has expired or was already used. Ask for a new one.");
        }
        UUID id = UUID.fromString(userId);
        passwords.set(id, "newPassword", password);
        users.find(id).filter(u -> u.email() != null).ifPresent(u -> users.markEmailVerified(id));
        sessions.endAll(id, "PASSWORD_CHANGED");
    }

    private static String key(String token) {
        return "reset:" + HexFormat.of().formatHex(Secrets.sha256(token));
    }
}
