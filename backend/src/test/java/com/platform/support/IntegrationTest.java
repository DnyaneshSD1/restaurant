package com.platform.support;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/** The whole application over HTTP, with helpers to set the scene. Each test makes its own people and restaurants. */
@SpringBootTest(properties = {"platform.relay.enabled=false", "platform.consumers.enabled=false", "platform.messages.enabled=false",
        "platform.analytics.rollup-ms=86400000"}) // tests run the summary job themselves
@AutoConfigureMockMvc
@ContextConfiguration(initializers = Infrastructure.class)
@Import({SentMessages.Config.class, MemoryStore.Config.class})
public abstract class IntegrationTest {
    protected static final String PASSWORD = "a long test sentence";
    private static final AtomicInteger NEXT = new AtomicInteger((int) (System.currentTimeMillis() / 1000 % 80_000_000));
    private static final String PASSWORD_HASH = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8().encode(PASSWORD);

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected SentMessages sent;
    @Autowired protected StringRedisTemplate redis;
    @Autowired private Environment environment;
    /** The table owner, so tests can arrange and inspect anything. The application never connects this way. */
    protected JdbcClient owner;

    @BeforeEach
    void prepare() {
        owner = JdbcClient.create(new DriverManagerDataSource(environment.getRequiredProperty("DB_URL"), "platform_owner", "owner"));
        // Attempts are counted per address, and every test calls from the same one.
        redis.delete(redis.keys("rate:*"));
        sent.clear();
    }

    protected Caller browser() {
        return new Caller(mvc, json, false);
    }

    protected Caller app() {
        return new Caller(mvc, json, true);
    }

    protected static String newPhone() {
        return "+919%09d".formatted(NEXT.incrementAndGet());
    }

    protected static String newEmail() {
        return "person" + NEXT.incrementAndGet() + "@example.com";
    }

    protected UUID newRestaurant(String name, String plan) {
        UUID id = UUID.randomUUID();
        owner.sql("INSERT INTO tenant (id, slug, name, status) VALUES (?, ?, ?, 'ACTIVE')").param(id).param("r-" + id).param(name).update();
        owner.sql("INSERT INTO subscription (tenant_id, plan_code, cycle, status, period_start, period_end) VALUES (?, ?, 'MONTHLY', 'ACTIVE', now(), now() + interval '1 month')").param(id).param(plan).update();
        return id;
    }

    /** A person with both a verified phone and email, and the password above. */
    protected Person newPerson() {
        Person p = new Person(UUID.randomUUID(), newPhone(), newEmail());
        owner.sql("INSERT INTO user_account (id, phone_e164, phone_verified_at, email, email_verified_at, full_name) VALUES (?, ?, now(), ?, now(), 'Asha Rao')").param(p.id()).param(p.phone()).param(p.email()).update();
        owner.sql("INSERT INTO credential (user_id, password_hash) VALUES (?, ?)").param(p.id()).param(PASSWORD_HASH).update();
        return p;
    }

    protected Person newMember(UUID tenant, String role) {
        Person p = newPerson();
        hire(tenant, p, role);
        return p;
    }

    protected void hire(UUID tenant, Person p, String role) {
        owner.sql("INSERT INTO membership (tenant_id, user_id, role_id) SELECT ?, ?, id FROM role WHERE code = ? AND tenant_id IS NULL").param(tenant).param(p.id()).param(role).update();
    }

    /** Signs in by email and checks that it went straight in. */
    protected Caller signedIn(Person p) {
        Caller c = browser();
        c.post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).ok().is("$.data.next", "SIGNED_IN");
        return c;
    }

    protected Caller superAdmin() {
        Person p = newPerson();
        owner.sql("UPDATE user_account SET is_platform_admin = true WHERE id = ?").param(p.id()).update();
        Caller c = browser();
        c.post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).ok().is("$.data.next", "MFA_SETUP");
        String secret = c.post("/me/mfa", null).ok().text("$.data.secret");
        c.post("/me/mfa/confirm", Map.of("code", Authenticator.code(secret, 0))).ok();
        c.post("/auth/experience", Map.of("kind", "PLATFORM")).ok();
        return c;
    }

    public record Person(UUID id, String phone, String email) {}
}
