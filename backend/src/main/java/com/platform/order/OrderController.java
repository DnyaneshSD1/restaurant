package com.platform.order;

import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.order.OrderData.Event;
import com.platform.order.OrderData.Input;
import com.platform.order.OrderData.LinesAdd;
import com.platform.order.OrderData.Order;
import com.platform.order.OrderData.Quote;
import com.platform.order.OrderData.Transition;
import com.platform.subscription.RequiresFeature;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Customers and employees share some of these addresses, so Orders itself decides who may do what there. */
@RestController
@RequestMapping("/api/v1/orders")
class OrderController {
    private final Orders orders;
    private final OrderReader reader;
    private final TenantTransactions transactions;

    OrderController(Orders orders, OrderReader reader, TenantTransactions transactions) {
        this.orders = orders;
        this.reader = reader;
        this.transactions = transactions;
    }

    @PostMapping("/quote")
    ApiResponse<Quote> quote(@Valid @RequestBody Input body) {
        return ApiResponse.ok("OK", orders.quote(Actor.current(), body));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<Order> create(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Input body) {
        return ApiResponse.ok("Order placed", orders.create(Actor.current(), key, body));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('order.view')")
    @RequiresFeature("orders.core")
    ApiResponse<List<Order>> list(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit, @RequestParam(required = false) UUID branchId,
                                  @RequestParam(defaultValue = "false") boolean live, @RequestParam(defaultValue = "") List<String> status) {
        Actor actor = Actor.current();
        int size = Cursor.limit(limit);
        return Cursor.page(transactions.in(actor.tenant(), () -> reader.page(actor, branchId, live, status, Cursor.parse(cursor, Cursor.NEWEST), size)), size, o -> new Cursor(o.createdAt(), o.id()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('order.view') or principal.kind().name() == 'CUSTOMER'")
    ApiResponse<Order> get(@PathVariable UUID id) {
        return ApiResponse.ok("OK", orders.get(Actor.current(), id));
    }

    @GetMapping("/{id}/events")
    @PreAuthorize("hasAuthority('order.view')")
    @RequiresFeature("orders.core")
    ApiResponse<List<Event>> events(@PathVariable UUID id) {
        Actor actor = Actor.current();
        return ApiResponse.ok("OK", transactions.in(actor.tenant(), () -> reader.events(actor, id)));
    }

    @PostMapping("/{id}/lines")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('order.create')")
    @RequiresFeature("orders.core")
    ApiResponse<Order> addLines(@PathVariable UUID id, @Valid @RequestBody LinesAdd body) {
        return ApiResponse.ok("Items added", orders.addLines(Actor.current(), id, body.lines(), body.version()));
    }

    /** Also open after the subscription expires, so nobody's dinner is stuck halfway. */
    @PostMapping("/{id}/transitions")
    ApiResponse<Order> move(@PathVariable UUID id, @Valid @RequestBody Transition body) {
        return ApiResponse.ok("Order updated", orders.move(Actor.current(), id, body.to(), body.reason(), body.version()));
    }
}
