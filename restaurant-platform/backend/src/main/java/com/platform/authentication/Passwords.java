package com.platform.authentication;

import com.platform.common.web.ApiException;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class Passwords {
    private static final int SHORTEST = 10;
    private static final int LONGEST = 128;
    // Long enough to pass the length rule, yet among the first guesses.
    private static final Set<String> COMMON = Set.of("1234567890", "12345678910", "0123456789", "password123", "password1234",
            "qwertyuiop", "qwerty12345", "iloveyou123", "india12345", "restaurant123", "welcome123", "admin12345", "abcdefghij", "1q2w3e4r5t");
    private final Argon2PasswordEncoder encoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final String decoy = encoder.encode("no account has this password");
    private final JdbcClient jdbc;

    Passwords(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Does the same work when the account or password does not exist, so timing reveals neither. */
    boolean matches(UUID userId, String password) {
        String hash = userId == null ? null : jdbc.sql("SELECT password_hash FROM credential WHERE user_id = ?").param(userId).query(String.class).optional().orElse(null);
        boolean right = encoder.matches(password, hash == null ? decoy : hash);
        return right && hash != null;
    }

    public void set(UUID userId, String field, String password) {
        check(field, password);
        jdbc.sql("""
                INSERT INTO credential (user_id, password_hash) VALUES (?, ?)
                ON CONFLICT (user_id) DO UPDATE SET password_hash = EXCLUDED.password_hash, must_change = false, changed_at = now()""")
                .param(userId).param(encoder.encode(password)).update();
    }

    static void check(String field, String password) {
        if (password.length() < SHORTEST || password.length() > LONGEST) {
            throw ApiException.field(field, "Use between 10 and 128 characters.");
        }
        if (COMMON.contains(password.toLowerCase(Locale.ROOT)) || password.chars().distinct().count() < 4) {
            throw ApiException.field(field, "This password is too easy to guess.");
        }
    }
}
