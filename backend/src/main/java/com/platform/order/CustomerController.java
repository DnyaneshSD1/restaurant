package com.platform.order;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** For customers: their orders at every restaurant. Each request finds the restaurant from the order, never from the client. */
@RestController
@RequestMapping("/api/v1")
class CustomerController {
    private final CustomerOrders orders;

    CustomerController(CustomerOrders orders) {
        this.orders = orders;
    }

    @GetMapping("/me/orders")
    ApiResponse<List<CustomerOrders.Summary>> mine(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int size = Cursor.limit(limit);
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        return Cursor.page(orders.mine(Actor.current(), before.at(), before.id(), size), size, o -> new Cursor(o.createdAt(), o.id()));
    }

    @GetMapping("/orders/{id}/tracking")
    ApiResponse<CustomerOrders.Tracking> track(@PathVariable UUID id) {
        return ApiResponse.ok("OK", orders.track(Actor.current(), id));
    }

    @PostMapping("/orders/{id}/review")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<CustomerOrders.Review> review(@PathVariable UUID id, @Valid @RequestBody CustomerOrders.ReviewInput body) {
        return ApiResponse.ok("Thank you for your review", orders.review(Actor.current(), id, body));
    }
}
