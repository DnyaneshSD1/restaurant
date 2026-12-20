package com.platform.user;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** One person has one account, whatever they do here. Phone and email are unique across the platform. */
@Repository
public class Users {
    private static final String SELECT = """
            SELECT id, phone_e164, email, email_verified_at IS NOT NULL, full_name, is_platform_admin, theme, status = 'ACTIVE' FROM user_account """;
    private final JdbcClient jdbc;

    Users(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserAccount> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = ?").param(id).query(Users::row).optional();
    }

    public Optional<UserAccount> findByEmail(String email) {
        return jdbc.sql(SELECT + " WHERE lower(email) = ?").param(email.toLowerCase(Locale.ROOT)).query(Users::row).optional();
    }

    public Optional<UserAccount> findByPhone(String phone) {
        return jdbc.sql(SELECT + " WHERE phone_e164 = ?").param(phone).query(Users::row).optional();
    }

    /** Call only once the person has proved they hold the number. */
    public UserAccount findOrCreateByVerifiedPhone(String phone) {
        jdbc.sql("""
                INSERT INTO user_account (phone_e164, phone_verified_at) VALUES (?, now())
                ON CONFLICT (phone_e164) DO UPDATE SET phone_verified_at = coalesce(user_account.phone_verified_at, now())""").param(phone).update();
        return findByPhone(phone).orElseThrow();
    }

    /**
     * Call only once the person has opened a link sent to the address. If another account merely claims the
     * address, unproven, it loses the claim: otherwise whoever typed it there first would share this account.
     */
    public UserAccount findOrCreateByVerifiedEmail(String email, String fullName) {
        Optional<UserAccount> known = findByEmail(email);
        if (known.isPresent() && known.get().emailVerified()) {
            return known.get();
        }
        known.ifPresent(claimed -> jdbc.sql("UPDATE user_account SET email = NULL WHERE id = ?").param(claimed.id()).update());
        jdbc.sql("INSERT INTO user_account (email, email_verified_at, full_name) VALUES (?, now(), ?)").param(email.toLowerCase(Locale.ROOT)).param(fullName).update();
        return findByEmail(email).orElseThrow();
    }

    public void markEmailVerified(UUID id) {
        jdbc.sql("UPDATE user_account SET email_verified_at = coalesce(email_verified_at, now()) WHERE id = ?").param(id).update();
    }

    /** Fills gaps only: a form never replaces a name or address the person already has. */
    public void completeProfile(UUID id, String fullName, String email) {
        jdbc.sql("UPDATE user_account SET full_name = coalesce(full_name, :name), email = coalesce(email, :email) WHERE id = :id")
                .param("name", fullName).param("email", email.toLowerCase(Locale.ROOT)).param("id", id).update();
    }

    public void update(UUID id, String fullName, String theme) {
        jdbc.sql("UPDATE user_account SET full_name = coalesce(:name, full_name), theme = coalesce(:theme, theme) WHERE id = :id")
                .param("name", fullName).param("theme", theme).param("id", id).update();
    }

    private static UserAccount row(ResultSet r, int n) throws SQLException {
        return new UserAccount(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getBoolean(4), r.getString(5), r.getBoolean(6), r.getString(7), r.getBoolean(8));
    }
}
