package com.platform.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.common.payments.Razorpay;
import com.platform.common.payments.RazorpayProperties;
import org.junit.jupiter.api.Test;

class RazorpaySignatureTest {
    @Test
    void webhookSignaturesAreHexHmacOfTheRawBody() {
        // From Razorpay's documented algorithm: HMAC-SHA256 of the body with the webhook secret, hex.
        String body = "{\"event\":\"payment.captured\"}";
        String sig = Razorpay.hex("secret", body);
        assertThat(sig).hasSize(64).matches("[0-9a-f]+");
        assertThat(Razorpay.validWebhook(body, sig, "secret")).isTrue();
        assertThat(Razorpay.validWebhook(body + " ", sig, "secret")).as("one byte changed").isFalse();
        assertThat(Razorpay.validWebhook(body, sig, "")).as("no secret, no trust").isFalse();
        assertThat(Razorpay.validWebhook(body, null, "secret")).isFalse();
    }

    @Test
    void checkoutSignsOrderAndPayment() {
        String sig = Razorpay.hex("key-secret", "order_1|pay_1");
        assertThat(Razorpay.validCheckout("order_1", "pay_1", sig, "key-secret")).isTrue();
        assertThat(Razorpay.validCheckout("order_2", "pay_1", sig, "key-secret")).isFalse();
    }

    @Test
    void missingCredentialsSwitchFeaturesOffAndAreNeverPrinted() {
        RazorpayProperties none = new RazorpayProperties(null, null, "", "", "", "", "", null);
        assertThat(none.platformAccount()).isFalse();
        assertThat(none.partner()).isFalse();
        assertThat(none.apiBase()).isEqualTo("https://api.razorpay.com");
        RazorpayProperties some = new RazorpayProperties(null, null, "rzp_live_x", "very-secret", "hook-secret", "client", "client-secret", "live");
        assertThat(some.platformAccount()).isTrue();
        assertThat(some.toString()).doesNotContain("very-secret", "hook-secret", "client-secret");
        assertThat(new Razorpay.Token("abc").toString()).doesNotContain("abc");
        assertThat(some.platformKey().toString()).doesNotContain("very-secret");
    }
}
