package com.platform.payment;

import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.payments.Razorpay;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.payment.PaymentData.Line;
import com.platform.payment.PaymentData.Settlement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Reconciliation: Razorpay's settlements, line by line, against the payments and refunds recorded here. A line that
 * does not match, or that we never recorded, is a problem for someone to look at; nothing is changed automatically.
 */
@Service
class Settlements {
    private static final Logger log = LoggerFactory.getLogger(Settlements.class);
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Gateways gateways;
    private final Razorpay razorpay;

    Settlements(JdbcClient jdbc, TenantTransactions transactions, Gateways gateways, Razorpay razorpay) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.gateways = gateways;
        this.razorpay = razorpay;
    }

    List<Settlement> page(Actor actor, Instant before, UUID beforeId, int limit) {
        return transactions.in(actor.tenant(), () -> jdbc.sql(SETTLEMENT + " WHERE s.tenant_id = current_tenant() AND (s.settled_on, s.id) < (:day, :id) ORDER BY s.settled_on DESC, s.id DESC LIMIT :limit")
                .param("day", before.atZone(java.time.ZoneOffset.UTC).toLocalDate()).param("id", beforeId).param("limit", limit + 1).query((r, n) -> settlement(r, null)).list());
    }

    /** Settlements are restaurant-wide, so only people who work at every branch see their lines. */
    Settlement get(Actor actor, UUID id) {
        return transactions.in(actor.tenant(), () -> {
            List<Line> lines = jdbc.sql("""
                    SELECT i.provider_entity_id, i.kind, i.amount_paise, i.fee_paise, i.tax_paise, i.payment_id, b.label, i.problem FROM settlement_item i
                      LEFT JOIN payment p ON p.tenant_id = i.tenant_id AND p.id = coalesce(i.payment_id, (SELECT payment_id FROM refund WHERE tenant_id = i.tenant_id AND id = i.refund_id))
                      LEFT JOIN bill b ON b.tenant_id = p.tenant_id AND b.id = p.bill_id
                     WHERE i.tenant_id = current_tenant() AND i.settlement_id = ? ORDER BY i.problem IS NULL, i.provider_entity_id""")
                    .param(id).query((r, n) -> new Line(r.getString(1), r.getString(2), r.getLong(3), r.getLong(4), r.getLong(5), r.getObject(6, UUID.class), r.getString(7), r.getString(8))).list();
            return jdbc.sql(SETTLEMENT + " WHERE s.tenant_id = current_tenant() AND s.id = ?").param(id).query((r, n) -> settlement(r, lines)).optional().orElseThrow(ApiException::notFound);
        });
    }

    /** Fetches the last seven days now. */
    PaymentData.Check refresh(Actor actor) {
        Gateways.Connected c = gateways.auth(actor.tenant());
        int[] totals = new int[2];
        LocalDate today = LocalDate.now(INDIA);
        for (int back = 0; back < 7; back++) {
            int[] r = fetch(actor.tenant(), c, today.minusDays(back));
            totals[0] += r[0];
            totals[1] += r[1];
        }
        return new PaymentData.Check(totals[0], totals[1]);
    }

    /** Every morning: the last three days for every connected account, since Razorpay settles a day or two after payment. */
    @Scheduled(cron = "${platform.payments.settlement-cron:0 30 6 * * *}", zone = "Asia/Kolkata")
    void nightly() {
        record Active(UUID tenantId, UUID accountId) {}
        for (Active a : jdbc.sql("SELECT tenant_id, gateway_account_id FROM active_gateways()").query(Active.class).list()) {
            try {
                TenantContext t = new TenantContext(a.tenantId(), null);
                Gateways.Connected c = gateways.auth(t);
                for (int back = 0; back < 3; back++) {
                    fetch(t, c, LocalDate.now(INDIA).minusDays(back));
                }
            } catch (RuntimeException e) {
                log.warn("Could not fetch settlements for {}: {}", a.tenantId(), e.getMessage());
            }
        }
    }

    /** One day of settlements: [settlements seen, problems found]. */
    int[] fetch(TenantContext tenant, Gateways.Connected c, LocalDate day) {
        List<JsonNode> items;
        try {
            items = razorpay.settledOn(c.token(), day.getYear(), day.getMonthValue(), day.getDayOfMonth());
        } catch (Razorpay.Failure f) {
            throw f.toApi();
        }
        Map<String, List<JsonNode>> bySettlement = new LinkedHashMap<>();
        for (JsonNode i : items) {
            String sid = i.path("settlement_id").asString("");
            if (!sid.isEmpty()) {
                bySettlement.computeIfAbsent(sid, k -> new ArrayList<>()).add(i);
            }
        }
        return transactions.in(tenant, () -> {
            int problems = 0;
            for (var e : bySettlement.entrySet()) {
                problems += record(c.accountId(), e.getKey(), day, e.getValue());
            }
            return new int[] {bySettlement.size(), problems};
        });
    }

    private int record(UUID account, String reference, LocalDate day, List<JsonNode> items) {
        long net = 0;
        long fee = 0;
        for (JsonNode i : items) {
            net += i.path("credit").asLong() - i.path("debit").asLong();
            fee += i.path("fee").asLong();
        }
        String utr = items.stream().map(i -> i.path("settlement_utr").asString(null)).filter(u -> u != null && !u.isBlank()).findFirst().orElse(null);
        UUID id = jdbc.sql("""
                INSERT INTO settlement (tenant_id, gateway_account_id, provider_settlement_ref, settled_on, gross_paise, fee_paise, net_paise, match_status, utr, item_count, checked_at)
                VALUES (current_tenant(), ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, now())
                ON CONFLICT (tenant_id, gateway_account_id, provider_settlement_ref) DO UPDATE SET gross_paise = EXCLUDED.gross_paise, fee_paise = EXCLUDED.fee_paise,
                       net_paise = EXCLUDED.net_paise, utr = coalesce(EXCLUDED.utr, settlement.utr), item_count = EXCLUDED.item_count, checked_at = now()
                RETURNING id""")
                .param(account).param(reference).param(day).param(net + fee).param(fee).param(net).param(utr).param(items.size()).query(UUID.class).single();
        int problems = 0;
        for (JsonNode i : items) {
            String kind = i.path("type").asString("adjustment");
            String entity = i.path("entity_id").asString();
            long amount = i.path("amount").asLong();
            UUID payment = null;
            UUID refund = null;
            String problem = null;
            switch (kind) {
                case "payment" -> {
                    record P(UUID id, long amount, String status) {}
                    Optional<P> p = jdbc.sql("SELECT id, amount_paise AS amount, status FROM payment WHERE tenant_id = current_tenant() AND gateway_account_id = ? AND provider_payment_ref = ?")
                            .param(account).param(entity).query(P.class).optional();
                    if (p.isEmpty()) {
                        problem = "Razorpay settled a payment that is not recorded here";
                    } else {
                        payment = p.get().id();
                        if (p.get().amount() != amount) {
                            problem = "Razorpay settled " + Payments.money(amount) + "; " + Payments.money(p.get().amount()) + " is recorded here";
                        } else if (!"CAPTURED".equals(p.get().status())) {
                            problem = "Recorded here as " + p.get().status().toLowerCase();
                        }
                    }
                }
                case "refund" -> {
                    record R(UUID id, long amount, String status) {}
                    Optional<R> r = jdbc.sql("SELECT id, amount_paise AS amount, status FROM refund WHERE tenant_id = current_tenant() AND provider_refund_ref = ?").param(entity).query(R.class).optional();
                    if (r.isEmpty()) {
                        problem = "Razorpay settled a refund that is not recorded here";
                    } else {
                        refund = r.get().id();
                        if (r.get().amount() != amount) {
                            problem = "Razorpay refunded " + Payments.money(amount) + "; " + Payments.money(r.get().amount()) + " is recorded here";
                        } else if ("FAILED".equals(r.get().status())) {
                            problem = "Recorded here as failed";
                        }
                    }
                }
                default -> problem = "A " + kind + " by Razorpay: check it in Razorpay's dashboard";
            }
            if (problem != null) {
                problems++;
            }
            jdbc.sql("""
                    INSERT INTO settlement_item (tenant_id, settlement_id, provider_entity_id, kind, amount_paise, fee_paise, tax_paise, payment_id, refund_id, problem)
                    VALUES (current_tenant(), ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (tenant_id, settlement_id, provider_entity_id) DO UPDATE SET amount_paise = EXCLUDED.amount_paise, fee_paise = EXCLUDED.fee_paise,
                           tax_paise = EXCLUDED.tax_paise, payment_id = EXCLUDED.payment_id, refund_id = EXCLUDED.refund_id, problem = EXCLUDED.problem""")
                    .param(id).param(entity).param(List.of("payment", "refund", "adjustment", "transfer").contains(kind) ? kind : "adjustment").param(amount)
                    .param(i.path("fee").asLong()).param(i.path("tax").asLong()).param(payment).param(refund).param(problem).update();
        }
        jdbc.sql("UPDATE settlement SET problem_count = ?, match_status = ? WHERE tenant_id = current_tenant() AND id = ?")
                .param(problems).param(problems == 0 ? "MATCHED" : "MISMATCH").param(id).update();
        return problems;
    }

    private static final String SETTLEMENT = "SELECT s.id, s.provider_settlement_ref, s.utr, s.settled_on, s.gross_paise, s.fee_paise, s.net_paise, s.match_status, s.item_count, s.problem_count, s.checked_at FROM settlement s";

    private static Settlement settlement(ResultSet r, List<Line> lines) throws SQLException {
        return new Settlement(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getObject(4, LocalDate.class), r.getLong(5), r.getLong(6), r.getLong(7), r.getString(8),
                r.getInt(9), r.getInt(10), lines);
    }
}
