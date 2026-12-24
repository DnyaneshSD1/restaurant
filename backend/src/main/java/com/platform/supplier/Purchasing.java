package com.platform.supplier;

import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.Cursor;
import com.platform.common.web.ErrorCode;
import com.platform.employee.Memberships;
import com.platform.inventory.Ledger;
import com.platform.inventory.Units;
import com.platform.supplier.SupplierData.Line;
import com.platform.supplier.SupplierData.PurchaseOrder;
import com.platform.supplier.SupplierData.Receipt;
import com.platform.supplier.SupplierData.ReceiptLine;
import com.platform.supplier.SupplierData.Supplier;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Suppliers and what is bought from them. An order is a draft until it is sent; then its lines are fixed and
 * goods can arrive against it, each delivery becoming a batch in stock at the price on the order.
 */
@Service
class Purchasing {
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Ledger ledger;
    private final Memberships memberships;
    private final AuditLog audit;

    Purchasing(JdbcClient jdbc, TenantTransactions transactions, Ledger ledger, Memberships memberships, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ledger = ledger;
        this.memberships = memberships;
        this.audit = audit;
    }

    // ---- suppliers

    List<Supplier> suppliers(Actor actor) {
        return transactions.in(actor.tenant(), () -> jdbc.sql("SELECT id, name, phone, email, gstin, address, archived_at IS NOT NULL FROM supplier WHERE tenant_id = current_tenant() ORDER BY archived_at IS NOT NULL, lower(name)")
                .query((r, n) -> new Supplier(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6), r.getBoolean(7))).list());
    }

    Supplier saveSupplier(Actor actor, UUID id, Supplier in) {
        return transactions.in(actor.tenant(), () -> {
            String name = in.name().strip();
            boolean taken = jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier WHERE tenant_id = current_tenant() AND lower(name) = lower(?) AND id IS DISTINCT FROM ?::uuid)").param(name).param(id).query(Boolean.class).single();
            if (taken) {
                throw ApiException.field("name", "There is already a supplier called " + name + ".");
            }
            boolean archived = Boolean.TRUE.equals(in.archived());
            UUID saved;
            if (id == null) {
                saved = jdbc.sql("INSERT INTO supplier (tenant_id, name, phone, email, gstin, address) VALUES (?, ?, ?, ?, ?, ?) RETURNING id")
                        .param(actor.tenantId()).param(name).param(blank(in.phone())).param(blank(in.email())).param(blank(in.gstin())).param(blank(in.address())).query(UUID.class).single();
            } else {
                int n = jdbc.sql("UPDATE supplier SET name = ?, phone = ?, email = ?, gstin = ?, address = ?, archived_at = CASE WHEN ? THEN coalesce(archived_at, now()) END WHERE tenant_id = current_tenant() AND id = ?")
                        .param(name).param(blank(in.phone())).param(blank(in.email())).param(blank(in.gstin())).param(blank(in.address())).param(archived).param(id).update();
                if (n == 0) {
                    throw ApiException.notFound();
                }
                saved = id;
            }
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, id == null ? "Added a supplier" : "Changed a supplier", "supplier", saved, null, Map.of("name", name, "archived", archived), null));
            return new Supplier(saved, name, blank(in.phone()), blank(in.email()), blank(in.gstin()), blank(in.address()), archived);
        });
    }

    // ---- purchase orders

    List<PurchaseOrder> page(Actor actor, UUID branchId, String status, Cursor before, int limit) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return transactions.in(actor.tenant(), () -> jdbc.sql("""
                SELECT id FROM purchase_order WHERE tenant_id = current_tenant() AND (:all OR branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR branch_id = :branch::uuid)
                   AND (:status::text IS NULL OR status = :status::text) AND (created_at, id) < (:at, :id) ORDER BY created_at DESC, id DESC LIMIT :limit""")
                .param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("branch", branchId).param("status", status)
                .param("at", Timestamp.from(before.at())).param("id", before.id()).param("limit", limit + 1).query(UUID.class).list().stream().map(this::one).toList());
    }

    PurchaseOrder get(Actor actor, UUID id) {
        return transactions.in(actor.tenant(), () -> mine(actor, id));
    }

    PurchaseOrder create(Actor actor, PurchaseOrder in) {
        actor.requireBranch(in.branchId());
        return transactions.in(actor.tenant(), () -> {
            checkParties(in);
            UUID id = jdbc.sql("INSERT INTO purchase_order (tenant_id, branch_id, supplier_id, expected_on, notes, created_by) VALUES (?, ?, ?, ?, ?, ?) RETURNING id")
                    .param(actor.tenantId()).param(in.branchId()).param(in.supplierId()).param(in.expectedOn()).param(blank(in.notes())).param(actor.userId()).query(UUID.class).single();
            writeLines(actor.tenantId(), id, in.lines());
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Created a purchase order", "purchase_order", id, null, Map.of("lines", in.lines().size()), null));
            return one(id);
        });
    }

    PurchaseOrder update(Actor actor, UUID id, PurchaseOrder in) {
        return transactions.in(actor.tenant(), () -> {
            PurchaseOrder now = locked(actor, id, in.version());
            actor.requireBranch(in.branchId());
            if (!"DRAFT".equals(now.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "Only a draft can be changed. This order has been " + words(now.status()) + ".");
            }
            checkParties(in);
            jdbc.sql("UPDATE purchase_order SET branch_id = ?, supplier_id = ?, expected_on = ?, notes = ? WHERE tenant_id = current_tenant() AND id = ?")
                    .param(in.branchId()).param(in.supplierId()).param(in.expectedOn()).param(blank(in.notes())).param(id).update();
            jdbc.sql("DELETE FROM purchase_order_line WHERE tenant_id = current_tenant() AND purchase_order_id = ?").param(id).update();
            writeLines(actor.tenantId(), id, in.lines());
            return one(id);
        });
    }

    PurchaseOrder send(Actor actor, UUID id, int version) {
        return move(actor, id, version, "DRAFT", "SENT", "Sent a purchase order", null);
    }

    /** Stop waiting: what arrived stays, the rest is no longer expected. */
    PurchaseOrder close(Actor actor, UUID id, int version) {
        return transactions.in(actor.tenant(), () -> {
            PurchaseOrder now = locked(actor, id, version);
            if (!Set.of("SENT", "PART_RECEIVED").contains(now.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This order is " + words(now.status()) + ".");
            }
            boolean anything = jdbc.sql("SELECT EXISTS (SELECT 1 FROM goods_receipt WHERE tenant_id = current_tenant() AND purchase_order_id = ?)").param(id).query(Boolean.class).single();
            if (!anything) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "Nothing has arrived on this order. Cancel it instead.");
            }
            jdbc.sql("UPDATE purchase_order SET status = 'RECEIVED' WHERE tenant_id = current_tenant() AND id = ?").param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Closed a purchase order short", "purchase_order", id, null, null, null));
            return one(id);
        });
    }

    PurchaseOrder cancel(Actor actor, UUID id, Integer version, String reason) {
        return transactions.in(actor.tenant(), () -> {
            PurchaseOrder now = locked(actor, id, version);
            if (!Set.of("DRAFT", "SENT").contains(now.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "PART_RECEIVED".equals(now.status()) ? "Goods have arrived on this order. Close it instead." : "This order is " + words(now.status()) + ".");
            }
            jdbc.sql("UPDATE purchase_order SET status = 'CANCELLED', cancel_reason = ? WHERE tenant_id = current_tenant() AND id = ?").param(reason.strip()).param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Cancelled a purchase order", "purchase_order", id, null, null, reason.strip()));
            return one(id);
        });
    }

    /**
     * Goods arrive: each line becomes a batch in stock at the order's price. More than was ordered needs someone
     * who may also change stock to approve it. The key makes a repeated tap return the first receipt.
     */
    Receipt receive(Actor actor, UUID id, String key, Receipt in) {
        if (key == null || key.length() < 16 || key.length() > 64) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "The Idempotency-Key must have 16 to 64 characters.");
        }
        boolean approveOver = Boolean.TRUE.equals(in.approveOverReceipt());
        if (approveOver && !actor.can("inventory.adjust")) {
            throw new org.springframework.security.access.AccessDeniedException("Approving extra goods needs inventory.adjust");
        }
        return transactions.in(actor.tenant(), () -> {
            String fullKey = actor.userId() + ":" + key;
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param(fullKey).query(r -> {});
            Optional<UUID> earlier = jdbc.sql("SELECT id FROM goods_receipt WHERE tenant_id = current_tenant() AND idempotency_key = ?").param(fullKey).query(UUID.class).optional();
            if (earlier.isPresent()) {
                return receipt(earlier.get());
            }
            jdbc.sql("SELECT id FROM purchase_order WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
            PurchaseOrder po = mine(actor, id);
            if (!Set.of("SENT", "PART_RECEIVED").contains(po.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "DRAFT".equals(po.status()) ? "Send the order before goods arrive on it." : "This order is " + words(po.status()) + ".");
            }
            UUID member = memberships.idOf(jdbc, actor.userId());
            UUID receipt = jdbc.sql("INSERT INTO goods_receipt (tenant_id, purchase_order_id, supplier_invoice_no, received_by, idempotency_key) VALUES (?, ?, ?, ?, ?) RETURNING id")
                    .param(actor.tenantId()).param(id).param(blank(in.supplierInvoiceNo())).param(member).param(fullKey).query(UUID.class).single();
            Set<UUID> seen = new HashSet<>();
            for (int i = 0; i < in.lines().size(); i++) {
                ReceiptLine got = in.lines().get(i);
                String field = "lines[" + i + "].";
                Line line = po.lines().stream().filter(l -> l.id().equals(got.purchaseLineId())).findFirst()
                        .orElseThrow(() -> ApiException.field(field + "purchaseLineId", "This line is not on the order."));
                if (!seen.add(line.id())) {
                    throw ApiException.field(field + "purchaseLineId", line.name() + " is listed twice.");
                }
                BigDecimal left = line.quantity().subtract(line.received());
                if (got.quantity().compareTo(left) > 0 && !approveOver) {
                    throw ApiException.field(field + "quantity", "Only " + plain(left.max(BigDecimal.ZERO)) + " " + line.unit() + " of " + line.name()
                            + " is still expected. Tick “Accept more than ordered” to take the extra.");
                }
                String base = ledger.ingredient(line.ingredientId()).orElseThrow()[1];
                BigDecimal quantity = Units.toBase(got.quantity(), line.unit(), base, field + "quantity", line.name());
                BigDecimal cost = BigDecimal.valueOf(line.unitCost()).divide(BigDecimal.valueOf(Units.factor(line.unit())), 6, RoundingMode.HALF_UP);
                UUID batch = ledger.batch(actor.tenantId(), po.branchId(), line.ingredientId(), blank(got.batchCode()), got.expiresOn(), cost);
                UUID receiptLine = jdbc.sql("""
                        INSERT INTO goods_receipt_line (tenant_id, receipt_id, purchase_order_line_id, quantity, expires_on, over_receipt_approved_by, batch_id)
                        VALUES (?, ?, ?, ?, ?, ?::uuid, ?) RETURNING id""")
                        .param(actor.tenantId()).param(receipt).param(line.id()).param(quantity).param(got.expiresOn()).param(got.quantity().compareTo(left) > 0 ? member : null).param(batch)
                        .query(UUID.class).single();
                ledger.record(new Ledger.Entry(actor.tenantId(), po.branchId(), line.ingredientId(), batch, "RECEIPT", quantity, cost, "RECEIPT_LINE", receiptLine, null, actor.userId()));
            }
            boolean complete = jdbc.sql("""
                    SELECT bool_and(coalesce(r.got, 0) >= l.quantity) FROM purchase_order_line l
                      LEFT JOIN (SELECT purchase_order_line_id, sum(quantity) AS got FROM goods_receipt_line WHERE tenant_id = current_tenant() GROUP BY 1) r ON r.purchase_order_line_id = l.id
                     WHERE l.tenant_id = current_tenant() AND l.purchase_order_id = ?""").param(id).query(Boolean.class).single();
            jdbc.sql("UPDATE purchase_order SET status = ? WHERE tenant_id = current_tenant() AND id = ?").param(complete ? "RECEIVED" : "PART_RECEIVED").param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Received goods", "purchase_order", id, null,
                    Map.of("lines", in.lines().size(), "invoice", Optional.ofNullable(blank(in.supplierInvoiceNo())).orElse("none")), null));
            return receipt(receipt);
        });
    }

    // ---- helpers

    private PurchaseOrder move(Actor actor, UUID id, int version, String from, String to, String what, String reason) {
        return transactions.in(actor.tenant(), () -> {
            PurchaseOrder now = locked(actor, id, version);
            if (!from.equals(now.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This order is " + words(now.status()) + ".");
            }
            jdbc.sql("UPDATE purchase_order SET status = ? WHERE tenant_id = current_tenant() AND id = ?").param(to).param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, what, "purchase_order", id, Map.of("status", from), Map.of("status", to), reason));
            return one(id);
        });
    }

    private PurchaseOrder locked(Actor actor, UUID id, Integer version) {
        jdbc.sql("SELECT id FROM purchase_order WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        PurchaseOrder now = mine(actor, id);
        if (version != null && !version.equals(now.version())) {
            throw new ApiException(ErrorCode.CONFLICT, "This order has changed. Check it and try again.");
        }
        return now;
    }

    private PurchaseOrder mine(Actor actor, UUID id) {
        PurchaseOrder po = jdbc.sql("SELECT EXISTS (SELECT 1 FROM purchase_order WHERE tenant_id = current_tenant() AND id = ?)").param(id).query(Boolean.class).single() ? one(id) : null;
        if (po == null || !actor.worksAt(po.branchId())) {
            throw ApiException.notFound();
        }
        return po;
    }

    private void checkParties(PurchaseOrder in) {
        if (!jdbc.sql("SELECT EXISTS (SELECT 1 FROM branch WHERE tenant_id = current_tenant() AND id = ?)").param(in.branchId()).query(Boolean.class).single()) {
            throw ApiException.field("branchId", "Choose one of your branches.");
        }
        Boolean archived = jdbc.sql("SELECT archived_at IS NOT NULL FROM supplier WHERE tenant_id = current_tenant() AND id = ?").param(in.supplierId()).query(Boolean.class).optional()
                .orElseThrow(() -> ApiException.field("supplierId", "Choose a supplier from the list."));
        if (archived) {
            throw ApiException.field("supplierId", "This supplier is archived.");
        }
    }

    private void writeLines(UUID tenant, UUID po, List<Line> lines) {
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            String field = "lines[" + i + "].";
            String[] ing = ledger.ingredient(l.ingredientId()).orElseThrow(() -> ApiException.field(field + "ingredientId", "Choose an ingredient from the list."));
            if (Boolean.parseBoolean(ing[2])) {
                throw ApiException.field(field + "ingredientId", ing[0] + " is archived.");
            }
            if (!seen.add(l.ingredientId())) {
                throw ApiException.field(field + "ingredientId", ing[0] + " is listed twice.");
            }
            BigDecimal base = Units.toBase(l.quantity(), l.unit(), ing[1], field + "unit", ing[0]);
            BigDecimal cost = BigDecimal.valueOf(l.unitCost()).divide(BigDecimal.valueOf(Units.factor(l.unit())), 6, RoundingMode.HALF_UP);
            jdbc.sql("INSERT INTO purchase_order_line (tenant_id, purchase_order_id, ingredient_id, quantity, unit_cost_paise, unit) VALUES (?, ?, ?, ?, ?, ?)")
                    .param(tenant).param(po).param(l.ingredientId()).param(base).param(cost).param(l.unit()).update();
        }
    }

    /** Lines read back in the unit they were written in; the total is rounded once, at the end. */
    private PurchaseOrder one(UUID id) {
        List<Line> lines = jdbc.sql("""
                SELECT l.id, l.ingredient_id, i.name, l.quantity, l.unit, u.factor, l.unit_cost_paise,
                       coalesce((SELECT sum(g.quantity) FROM goods_receipt_line g WHERE g.tenant_id = l.tenant_id AND g.purchase_order_line_id = l.id), 0)
                  FROM purchase_order_line l JOIN ingredient i ON i.tenant_id = l.tenant_id AND i.id = l.ingredient_id JOIN unit u ON u.code = l.unit
                 WHERE l.tenant_id = current_tenant() AND l.purchase_order_id = ? ORDER BY i.name""").param(id).query((r, n) -> {
                    BigDecimal factor = r.getBigDecimal(6);
                    return new Line(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), plain(r.getBigDecimal(4).divide(factor, 3, RoundingMode.HALF_UP)), r.getString(5),
                            r.getBigDecimal(7).multiply(factor).setScale(0, RoundingMode.HALF_UP).longValueExact(), plain(r.getBigDecimal(8).divide(factor, 3, RoundingMode.HALF_UP)));
                }).list();
        BigDecimal total = jdbc.sql("SELECT coalesce(sum(quantity * unit_cost_paise), 0) FROM purchase_order_line WHERE tenant_id = current_tenant() AND purchase_order_id = ?").param(id).query(BigDecimal.class).single();
        return jdbc.sql("""
                SELECT p.id, p.branch_id, p.supplier_id, s.name, b.name, p.status, p.expected_on, p.notes, p.version, p.created_at, p.cancel_reason FROM purchase_order p
                  JOIN supplier s ON s.tenant_id = p.tenant_id AND s.id = p.supplier_id JOIN branch b ON b.tenant_id = p.tenant_id AND b.id = p.branch_id
                 WHERE p.tenant_id = current_tenant() AND p.id = ?""").param(id)
                .query((r, n) -> new PurchaseOrder(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getString(4), r.getString(5), r.getString(6),
                        r.getObject(7, java.time.LocalDate.class), r.getString(8), lines, total.setScale(0, RoundingMode.HALF_UP).longValueExact(), r.getInt(9),
                        r.getObject(10, OffsetDateTime.class).toInstant(), r.getString(11))).single();
    }

    private Receipt receipt(UUID id) {
        String invoice = jdbc.sql("SELECT supplier_invoice_no FROM goods_receipt WHERE tenant_id = current_tenant() AND id = ?").param(id).query(String.class).optional().orElse(null);
        List<ReceiptLine> lines = jdbc.sql("""
                SELECT g.purchase_order_line_id, g.quantity / u.factor, g.expires_on, x.batch_code FROM goods_receipt_line g
                  JOIN purchase_order_line l ON l.tenant_id = g.tenant_id AND l.id = g.purchase_order_line_id JOIN unit u ON u.code = l.unit
                  LEFT JOIN stock_batch x ON x.tenant_id = g.tenant_id AND x.id = g.batch_id WHERE g.tenant_id = current_tenant() AND g.receipt_id = ?""").param(id)
                .query((r, n) -> new ReceiptLine(r.getObject(1, UUID.class), plain(r.getBigDecimal(2).setScale(3, RoundingMode.HALF_UP)), r.getObject(3, java.time.LocalDate.class), r.getString(4))).list();
        return new Receipt(id, invoice, lines, null);
    }

    private static String words(String status) {
        return switch (status) {
            case "PART_RECEIVED" -> "partly received";
            default -> status.toLowerCase();
        };
    }

    private static BigDecimal plain(BigDecimal b) {
        BigDecimal s = b.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
