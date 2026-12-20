package com.platform.restaurant;

import com.platform.common.audit.AuditReader;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.subscription.RequiresFeature;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AuditController {
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final AuditReader audit;

    AuditController(JdbcClient jdbc, TenantTransactions transactions, AuditReader audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.audit = audit;
    }

    @GetMapping("/api/v1/audit-log")
    @PreAuthorize("hasAuthority('audit.view')")
    @RequiresFeature("restaurant.profile")
    ApiResponse<List<AuditReader.Row>> list(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return transactions.in(Actor.current().tenant(), () -> audit.page(jdbc, cursor, Cursor.limit(limit)));
    }
}
