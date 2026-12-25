package com.platform.support;

import com.platform.common.payments.Razorpay;
import com.platform.integration.DeliveryPlatform;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Tests only: an adapter in a made-up format, standing in for an app's approved one, so the framework can be tested
 * end to end. Signed with HMAC-SHA256 of the body in X-Test-Signature. Production has no adapter at all.
 */
@Component
public class TestPlatform implements DeliveryPlatform {
    public record Sent(String what, String ref, String value) {}

    public final List<Sent> sent = Collections.synchronizedList(new ArrayList<>());
    /** The next sends fail this way, one each, then succeed. */
    public final List<Failure> failNext = Collections.synchronizedList(new ArrayList<>());
    private final ObjectMapper json = new ObjectMapper();

    @Override
    public String provider() {
        return "MIDDLEWARE";
    }

    @Override
    public boolean verified(Connection c, byte[] body, Map<String, String> headers) {
        return c.secret() != null && Razorpay.hex(new String(c.secret(), StandardCharsets.UTF_8), new String(body, StandardCharsets.UTF_8)).equals(headers.get("x-test-signature"));
    }

    @Override
    public Event read(byte[] body, Map<String, String> headers) {
        JsonNode e;
        try {
            e = json.readTree(body);
        } catch (RuntimeException x) {
            throw new IllegalArgumentException("Not JSON");
        }
        if (!e.hasNonNull("id")) {
            throw new IllegalArgumentException("No id");
        }
        List<IncomingOrder> orders = new ArrayList<>();
        for (JsonNode o : e.path("orders")) {
            List<IncomingLine> lines = new ArrayList<>();
            for (JsonNode l : o.path("lines")) {
                lines.add(new IncomingLine(l.path("item").asString(), l.path("qty").asInt(1), l.path("note").asString(null)));
            }
            orders.add(new IncomingOrder(o.path("ref").asString(null), o.path("notes").asString(null), lines));
        }
        return new Event(e.path("id").asString(), orders);
    }

    @Override
    public void sendStatus(Connection c, String externalRef, String status, String reason) throws Failure {
        fail();
        sent.add(new Sent("status", externalRef, status));
    }

    @Override
    public void sendStock(Connection c, String externalItemRef, boolean available) throws Failure {
        fail();
        sent.add(new Sent("stock", externalItemRef, String.valueOf(available)));
    }

    private void fail() throws Failure {
        if (!failNext.isEmpty()) {
            throw failNext.removeFirst();
        }
    }
}
