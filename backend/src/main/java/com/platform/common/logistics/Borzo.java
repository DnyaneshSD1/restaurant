package com.platform.common.logistics;

import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Borzo's Business API for India (version 1.8), as its public documentation describes it: calculate-order,
 * create-order and cancel-order, authorised by the account's token in X-DV-Auth-Token, with callbacks signed by
 * HMAC-SHA256 of the body in X-DV-Signature (hex). Phones are digits with the country code; money is rupees as text.
 */
@Component
@EnableConfigurationProperties(BorzoProperties.class)
public class Borzo {
    private static final Logger log = LoggerFactory.getLogger(Borzo.class);
    /** A motorbike, up to 20 kg: food. */
    public static final int MOTORBIKE = 8;

    /** One stop. {@code clientOrderId} names our order on the drop point. */
    public record Point(String address, String phone, String name, String clientOrderId, String note, BigDecimal latitude, BigDecimal longitude) {}

    public record Booked(long orderId, String status, long feePaise, String trackingUrl) {}

    /** A refusal or outage at Borzo. {@code status} is Borzo's HTTP status, or 0 when it could not be reached. */
    public static class Failure extends RuntimeException {
        private final int status;

        public Failure(int status, String message) {
            super(message);
            this.status = status;
        }

        public boolean refused() {
            return status >= 400 && status < 500;
        }

        public ApiException toApi() {
            return refused() ? new ApiException(ErrorCode.CONFLICT, "Borzo refused this: " + getMessage())
                    : new ApiException(ErrorCode.UNAVAILABLE, "Borzo could not be reached. Nothing was booked; please try again.");
        }
    }

    private final BorzoProperties properties;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().proxy(java.net.ProxySelector.getDefault()).connectTimeout(Duration.ofSeconds(5)).build();

    Borzo(BorzoProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
    }

    /** What Borzo would charge now, in paise. */
    public long calculate(String token, String mode, String matter, List<Point> points) {
        JsonNode r = call(token, mode, "/calculate-order", order(matter, points));
        return paise(r.path("order").path("payment_amount").asString("0"));
    }

    public Booked create(String token, String mode, String matter, List<Point> points) {
        JsonNode o = call(token, mode, "/create-order", order(matter, points)).path("order");
        String tracking = null;
        for (JsonNode p : o.path("points")) {
            if (p.hasNonNull("client_order_id") && p.hasNonNull("tracking_url")) {
                tracking = p.path("tracking_url").asString();
            }
        }
        return new Booked(o.path("order_id").asLong(), o.path("status").asString(""), paise(o.path("payment_amount").asString("0")), tracking);
    }

    public void cancel(String token, String mode, long orderId) {
        call(token, mode, "/cancel-order", Map.of("order_id", orderId));
    }

    public static boolean validCallback(byte[] body, String signature, String secret) {
        if (signature == null || secret == null || secret.isEmpty()) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = java.util.HexFormat.of().formatHex(mac.doFinal(body));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), signature.trim().toLowerCase().getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** "+919876543210" becomes "919876543210", as Borzo wants it. */
    public static String phone(String e164) {
        return e164 == null ? null : e164.replaceAll("[^0-9]", "");
    }

    static long paise(String rupees) {
        try {
            return new BigDecimal(rupees).movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return 0;
        }
    }

    private Map<String, Object> order(String matter, List<Point> points) {
        List<Map<String, Object>> stops = new ArrayList<>();
        for (Point p : points) {
            Map<String, Object> stop = new LinkedHashMap<>();
            stop.put("address", p.address());
            Map<String, Object> contact = new LinkedHashMap<>();
            contact.put("phone", phone(p.phone()));
            if (p.name() != null) {
                contact.put("name", p.name());
            }
            stop.put("contact_person", contact);
            if (p.clientOrderId() != null) {
                stop.put("client_order_id", p.clientOrderId());
            }
            if (p.note() != null) {
                stop.put("note", p.note());
            }
            if (p.latitude() != null && p.longitude() != null) {
                stop.put("latitude", p.latitude().toPlainString());
                stop.put("longitude", p.longitude().toPlainString());
            }
            stops.add(stop);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("matter", matter);
        body.put("vehicle_type_id", MOTORBIKE);
        body.put("points", stops);
        return body;
    }

    private JsonNode call(String token, String mode, String path, Object body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.base(mode) + path)).timeout(Duration.ofSeconds(15))
                .header("X-DV-Auth-Token", token).header("Accept", "application/json").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            log.warn("Borzo could not be reached: {}", e.toString());
            throw new Failure(0, "could not be reached");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure(0, "interrupted");
        }
        JsonNode parsed;
        try {
            parsed = response.body() == null || response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body());
        } catch (RuntimeException e) {
            parsed = json.createObjectNode();
        }
        if (response.statusCode() >= 300 || !parsed.path("is_successful").asBoolean(false)) {
            List<String> errors = new ArrayList<>();
            parsed.path("errors").forEach(e -> errors.add(e.asString()));
            JsonNode params = parsed.path("parameter_errors");
            if (params.isObject() || params.isArray()) {
                errors.add(describe(params));
            }
            String message = errors.isEmpty() ? "status " + response.statusCode() : String.join("; ", errors);
            log.warn("Borzo answered {} to {}: {}", response.statusCode(), path, message);
            throw new Failure(response.statusCode() >= 300 ? response.statusCode() : 400, message);
        }
        return parsed;
    }

    /** Borzo mirrors the request's shape with error codes in it; flattened to "points.1.contact_person.phone: invalid_phone". */
    private static String describe(JsonNode errors) {
        List<String> out = new ArrayList<>();
        walk("", errors, out);
        return String.join(", ", out);
    }

    private static void walk(String at, JsonNode node, List<String> out) {
        if (node.isArray() && node.size() > 0 && node.get(0).isString()) {
            List<String> codes = new ArrayList<>();
            node.forEach(n -> codes.add(n.asString()));
            out.add(at + ": " + String.join("/", codes));
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                walk(at + "." + i, node.get(i), out);
            }
        } else if (node.isObject()) {
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                walk(at.isEmpty() ? e.getKey() : at + "." + e.getKey(), e.getValue(), out);
            }
        }
    }
}
