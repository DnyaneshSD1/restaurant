package com.platform.payment;

import com.platform.common.audit.AuditLog;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.payments.Razorpay;
import com.platform.common.security.Actor;
import com.platform.common.security.Sealer;
import com.platform.common.security.Secrets;
import com.platform.common.security.SecurityProperties;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.payment.PaymentData.Gateway;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * The restaurant's own Razorpay account, connected through Razorpay's partner sign-in. The platform never holds the
 * restaurant's money or its Razorpay password: it keeps the tokens Razorpay issues, sealed with the data key.
 */
@Service
class Gateways {
    private static final Logger log = LoggerFactory.getLogger(Gateways.class);
    static final List<String> EVENTS = List.of("payment.captured", "payment.failed", "payment_link.paid", "payment_link.expired", "payment_link.cancelled",
            "refund.processed", "refund.failed");
    private static final Duration STATE_LIFE = Duration.ofMinutes(30);

    record Account(UUID id, String publicId, String accountRef, String status) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Razorpay razorpay;
    private final Sealer sealer;
    private final AuditLog audit;
    private final byte[] stateKey;
    private final String origin;

    Gateways(JdbcClient jdbc, TenantTransactions transactions, Razorpay razorpay, Sealer sealer, AuditLog audit, SecurityProperties security,
             @Value("${platform.public-origin}") String origin) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.razorpay = razorpay;
        this.sealer = sealer;
        this.audit = audit;
        this.stateKey = Secrets.sha256("razorpay-connect:" + security.dataKey());
        this.origin = origin;
    }

    String redirectUri() {
        return origin + "/restaurant/payments/connect";
    }

    String webhookUrl(String publicId) {
        return origin + "/api/v1/webhooks/razorpay/" + publicId;
    }

    Gateway view(Actor actor) {
        return transactions.in(actor.tenant(), () -> view(actor.tenantId()));
    }

    private Gateway view(UUID tenantId) {
        record Row(String publicId, String accountRef, String status, String mode, OffsetDateTime connectedAt, String problem) {}
        Optional<Row> row = jdbc.sql("SELECT public_id, account_ref, status, mode, connected_at, problem FROM gateway_account WHERE tenant_id = current_tenant() AND provider = 'RAZORPAY'")
                .query(Row.class).optional().filter(r -> !"DISABLED".equals(r.status()));
        boolean available = razorpay.properties().partner();
        if (row.isEmpty()) {
            return new Gateway("RAZORPAY", "NOT_CONNECTED", available, null, null, null, available ? razorpay.authorizeUrl(state(tenantId), redirectUri()) : null, null,
                    available ? null : "Connecting a Razorpay account is not available on this platform yet.");
        }
        Row r = row.get();
        return new Gateway("RAZORPAY", r.status(), available, r.accountRef(), r.mode(), webhookUrl(r.publicId()),
                available && !"ACTIVE".equals(r.status()) ? razorpay.authorizeUrl(state(tenantId), redirectUri()) : null, r.connectedAt().toInstant(), r.problem());
    }

    /** Finishes Razorpay's sign-in: swaps the code for tokens and points the account's payment events here. */
    Gateway connect(Actor actor, String code, String state) {
        if (!razorpay.properties().partner()) {
            throw new ApiException(ErrorCode.CONFLICT, "Connecting a Razorpay account is not available on this platform yet.");
        }
        if (!validState(state, actor.tenantId())) {
            throw ApiException.field("state", "This sign-in has expired or was started elsewhere. Start again from Payments.");
        }
        Razorpay.Tokens tokens;
        try {
            tokens = razorpay.exchange(code, redirectUri());
        } catch (Razorpay.Failure f) {
            throw f.refused() ? ApiException.field("authorizationCode", "Razorpay did not accept this sign-in. Start again from Payments.") : f.toApi();
        }
        String secret = Razorpay.newWebhookSecret();
        Account account = transactions.in(actor.tenant(), () -> {
            UUID member = jdbc.sql("SELECT id FROM membership WHERE tenant_id = current_tenant() AND user_id = ?").param(actor.userId()).query(UUID.class).optional().orElse(null);
            Account a = jdbc.sql("""
                    INSERT INTO gateway_account (tenant_id, provider, public_id, account_ref, secret_ref, status, mode, connected_by, connected_at, problem)
                    VALUES (current_tenant(), 'RAZORPAY', ?, ?, 'gateway_credential', 'PENDING', ?, ?, now(), NULL)
                    ON CONFLICT (tenant_id, provider) DO UPDATE SET account_ref = EXCLUDED.account_ref, status = 'PENDING', mode = EXCLUDED.mode,
                           connected_by = EXCLUDED.connected_by, connected_at = now(), problem = NULL
                    RETURNING id, public_id, account_ref, status""")
                    .param(Secrets.token().substring(0, 32)).param(tokens.accountId()).param(razorpay.properties().oauthMode()).param(member).query(Account.class).single();
            jdbc.sql("""
                    INSERT INTO gateway_credential (tenant_id, gateway_account_id, sealed_access, sealed_refresh, sealed_webhook_secret, public_token, access_expires_at)
                    VALUES (current_tenant(), ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (tenant_id, gateway_account_id) DO UPDATE SET sealed_access = EXCLUDED.sealed_access, sealed_refresh = EXCLUDED.sealed_refresh,
                           sealed_webhook_secret = EXCLUDED.sealed_webhook_secret, public_token = EXCLUDED.public_token, access_expires_at = EXCLUDED.access_expires_at,
                           refreshed_at = now(), webhook_ref = NULL""")
                    .param(a.id()).param(seal(tokens.accessToken())).param(seal(tokens.refreshToken())).param(seal(secret)).param(tokens.publicToken())
                    .param(Timestamp.from(Instant.now().plusSeconds(tokens.expiresInSeconds()))).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), AuditLog.By.MEMBER, "Connected a Razorpay account", "gateway_account", a.id(), null,
                    Map.of("account", tokens.accountId()), null));
            return a;
        });
        String problem = null;
        String hook = null;
        try {
            hook = razorpay.createWebhook(new Razorpay.Token(tokens.accessToken()), tokens.accountId(), webhookUrl(account.publicId()), secret, EVENTS);
        } catch (Razorpay.Failure f) {
            problem = "Payment events could not be set up in Razorpay (" + f.getMessage() + "). Connect again, or ask support.";
        }
        String made = hook;
        String trouble = problem;
        return transactions.in(actor.tenant(), () -> {
            jdbc.sql("UPDATE gateway_account SET status = ?, problem = ? WHERE tenant_id = current_tenant() AND id = ?").param(trouble == null ? "ACTIVE" : "PENDING").param(trouble)
                    .param(account.id()).update();
            jdbc.sql("UPDATE gateway_credential SET webhook_ref = ? WHERE tenant_id = current_tenant() AND gateway_account_id = ?").param(made).param(account.id()).update();
            return view(actor.tenantId());
        });
    }

    Gateway disconnect(Actor actor) {
        Optional<String> token = transactions.in(actor.tenant(), () -> credential(actor.tenantId()).map(c -> c.access()));
        token.ifPresent(t -> {
            try {
                razorpay.revoke(t);
            } catch (Razorpay.Failure f) {
                log.warn("Razorpay did not confirm revoking a token: {}", f.getMessage());
            }
        });
        return transactions.in(actor.tenant(), () -> {
            UUID id = jdbc.sql("UPDATE gateway_account SET status = 'DISABLED', problem = NULL WHERE tenant_id = current_tenant() AND provider = 'RAZORPAY' AND status <> 'DISABLED' RETURNING id")
                    .query(UUID.class).optional().orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "No Razorpay account is connected."));
            byte[] nothing = seal("");
            jdbc.sql("UPDATE gateway_credential SET sealed_access = ?, sealed_refresh = ?, access_expires_at = now() WHERE tenant_id = current_tenant() AND gateway_account_id = ?")
                    .param(nothing).param(nothing).param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), AuditLog.By.MEMBER, "Disconnected the Razorpay account", "gateway_account", id, null, null, null));
            return view(actor.tenantId());
        });
    }

    // ---- credentials, for the other services here

    record Credential(UUID accountId, String access, String refresh, String webhookSecret, Instant expiresAt, String status) {}

    /** Inside a tenant transaction. */
    Optional<Credential> credential(UUID tenantId) {
        return jdbc.sql("""
                SELECT g.id, c.sealed_access, c.sealed_refresh, c.sealed_webhook_secret, c.access_expires_at, g.status FROM gateway_account g
                  JOIN gateway_credential c ON c.tenant_id = g.tenant_id AND c.gateway_account_id = g.id
                 WHERE g.tenant_id = current_tenant() AND g.provider = 'RAZORPAY'""")
                .query((r, n) -> new Credential(r.getObject(1, UUID.class), open(r.getBytes(2)), open(r.getBytes(3)), open(r.getBytes(4)), r.getObject(5, OffsetDateTime.class).toInstant(),
                        r.getString(6))).optional();
    }

    /** The account's token for a call, refreshed first if it is about to run out. Call outside any transaction. */
    Connected auth(TenantContext tenant) {
        Credential c = transactions.in(tenant, () -> credential(tenant.tenantId()))
                .filter(x -> "ACTIVE".equals(x.status()))
                .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "Connect the restaurant's Razorpay account first, in Payments."));
        if (c.expiresAt().isBefore(Instant.now().plus(Duration.ofDays(1)))) {
            c = refresh(tenant, c);
        }
        return new Connected(c.accountId(), new Razorpay.Token(c.access()));
    }

    record Connected(UUID accountId, Razorpay.Token token) {}

    private Credential refresh(TenantContext tenant, Credential c) {
        Razorpay.Tokens t;
        try {
            t = razorpay.refresh(c.refresh());
        } catch (Razorpay.Failure f) {
            if (f.refused()) {
                transactions.in(tenant, () -> jdbc.sql("UPDATE gateway_account SET status = 'PENDING', problem = ? WHERE tenant_id = current_tenant() AND id = ?")
                        .param("Razorpay no longer accepts this connection. Connect the account again.").param(c.accountId()).update());
                throw new ApiException(ErrorCode.CONFLICT, "Razorpay no longer accepts this connection. Connect the account again in Payments.");
            }
            throw f.toApi();
        }
        transactions.in(tenant, () -> jdbc.sql("""
                UPDATE gateway_credential SET sealed_access = ?, sealed_refresh = ?, public_token = ?, access_expires_at = ?, refreshed_at = now()
                 WHERE tenant_id = current_tenant() AND gateway_account_id = ?""")
                .param(seal(t.accessToken())).param(seal(t.refreshToken())).param(t.publicToken()).param(Timestamp.from(Instant.now().plusSeconds(t.expiresInSeconds())))
                .param(c.accountId()).update());
        return new Credential(c.accountId(), t.accessToken(), t.refreshToken(), c.webhookSecret(), Instant.now().plusSeconds(t.expiresInSeconds()), c.status());
    }

    /** Tokens last 90 days and their refresh tokens 180; refreshing every night keeps both well inside that. */
    @Scheduled(cron = "${platform.payments.refresh-cron:0 15 3 * * *}", zone = "Asia/Kolkata")
    void refreshAll() {
        record Active(UUID tenantId, UUID accountId) {}
        for (Active a : jdbc.sql("SELECT tenant_id, gateway_account_id FROM active_gateways()").query(Active.class).list()) {
            try {
                TenantContext t = new TenantContext(a.tenantId(), null);
                Optional<Credential> c = transactions.in(t, () -> credential(a.tenantId()));
                if (c.isPresent() && c.get().expiresAt().isBefore(Instant.now().plus(Duration.ofDays(30)))) {
                    refresh(t, c.get());
                }
            } catch (RuntimeException e) {
                log.warn("Could not refresh the Razorpay token of {}: {}", a.tenantId(), e.getMessage());
            }
        }
    }

    // ---- the state that ties Razorpay's answer to the sign-in started here

    String state(UUID tenantId) {
        String body = tenantId + "." + Instant.now().plus(STATE_LIFE).getEpochSecond();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(body.getBytes(StandardCharsets.UTF_8)) + "." + Secrets.hmac(stateKey, body);
    }

    boolean validState(String state, UUID tenantId) {
        try {
            String[] parts = state.split("\\.");
            String body = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            String[] fields = body.split("\\.");
            return parts.length == 2 && Secrets.same(Secrets.hmac(stateKey, body), parts[1]) && fields[0].equals(tenantId.toString())
                    && Instant.ofEpochSecond(Long.parseLong(fields[1])).isAfter(Instant.now());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private byte[] seal(String s) {
        return sealer.seal(s.getBytes(StandardCharsets.UTF_8));
    }

    private String open(byte[] b) {
        return new String(sealer.open(b), StandardCharsets.UTF_8);
    }
}
