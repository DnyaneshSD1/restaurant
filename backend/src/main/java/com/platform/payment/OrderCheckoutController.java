package com.platform.payment;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderCheckoutController {
    private final OrderCheckout checkout;

    OrderCheckoutController(OrderCheckout checkout) {
        this.checkout = checkout;
    }

    @PostMapping("/api/v1/orders/{id}/checkout")
    ApiResponse<OrderCheckout.OrderPayment> pay(@PathVariable UUID id, @RequestHeader("Idempotency-Key") String key) {
        return ApiResponse.ok("Opening Razorpay", checkout.pay(Actor.current(), id, key));
    }
}
