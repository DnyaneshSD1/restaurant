package com.platform.notification;

import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class NoticeController {
    record Device(@NotBlank @Size(max = 4096) String token, @NotNull @Pattern(regexp = "CUSTOMER|STAFF") String app, @NotNull @Pattern(regexp = "ANDROID|IOS|WEB") String platform) {}

    record Ticket(String ticket, long expiresIn, String url) {}

    private final Notices notices;
    private final LiveSocket live;
    private final TenantTransactions transactions;
    private final JdbcClient jdbc;

    NoticeController(Notices notices, LiveSocket live, TenantTransactions transactions, JdbcClient jdbc) {
        this.notices = notices;
        this.live = live;
        this.transactions = transactions;
        this.jdbc = jdbc;
    }

    /** Notices belong to a restaurant. Customers get theirs with the customer app in Phase 7. */
    @GetMapping("/me/notifications")
    ApiResponse<List<Notices.Notice>> mine(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit, @RequestParam(defaultValue = "false") boolean unread) {
        Actor actor = Actor.current();
        if (actor.kind() != Actor.Kind.STAFF) {
            return ApiResponse.page("OK", List.of(), null);
        }
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        int size = Cursor.limit(limit);
        return Cursor.page(transactions.in(actor.tenant(), () -> notices.page(actor.userId(), unread, before.at(), before.id(), size + 1)), size, n -> new Cursor(n.createdAt(), n.id()));
    }

    @PostMapping("/me/notifications/{id}/read")
    ApiResponse<Void> read(@PathVariable UUID id) {
        return markRead(id);
    }

    @PostMapping("/me/notifications/read-all")
    ApiResponse<Void> readAll() {
        return markRead(null);
    }

    private ApiResponse<Void> markRead(UUID id) {
        Actor actor = Actor.current();
        if (actor.kind() == Actor.Kind.STAFF) {
            transactions.in(actor.tenant(), () -> jdbc.sql("UPDATE notification SET read_at = now() WHERE tenant_id = current_tenant() AND user_id = ? AND read_at IS NULL AND (?::uuid IS NULL OR id = ?::uuid)")
                    .param(actor.userId()).param(id).param(id).update());
        }
        return ApiResponse.ok("Done", null);
    }

    /** Kept for push messages, which start once a Firebase project is connected. */
    @PutMapping("/me/devices")
    ApiResponse<Void> device(@Valid @RequestBody Device d) {
        Actor actor = Actor.current();
        transactions.in(actor.self(), () -> jdbc.sql("""
                INSERT INTO device_token (token, user_id, app, platform) VALUES (?, ?, ?, ?)
                ON CONFLICT (token) DO UPDATE SET user_id = EXCLUDED.user_id, app = EXCLUDED.app, platform = EXCLUDED.platform, last_seen_at = now()""")
                .param(d.token()).param(actor.userId()).param(d.app()).param(d.platform()).update());
        return ApiResponse.ok("Done", null);
    }

    @PostMapping("/live/tickets")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<Ticket> ticket() {
        return ApiResponse.ok("OK", new Ticket(live.ticket(Actor.current()), LiveSocket.TICKET.toSeconds(), "/api/v1/live"));
    }
}
