package com.platform.subscription;

import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class EntitlementController {
    private final Entitlements entitlements;
    private final TenantTransactions transactions;
    private final JdbcClient jdbc;

    EntitlementController(Entitlements entitlements, TenantTransactions transactions, JdbcClient jdbc) {
        this.entitlements = entitlements;
        this.transactions = transactions;
        this.jdbc = jdbc;
    }

    @GetMapping("/api/v1/me/entitlements")
    ApiResponse<Entitlements.All> mine() {
        Actor actor = Actor.current();
        return ApiResponse.ok("OK", transactions.in(actor.tenant(), () -> entitlements.all(jdbc, actor.tenant())));
    }
}
