package com.platform.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Borzo's Business API 1.8 for India, in the test JVM, answering as its public documentation shows: is_successful,
 * order with order_id, status, payment_amount as rupee text, points with tracking_url; errors with parameter_errors.
 */
public final class FakeBorzo {
    public record Call(String path, String token, JsonNode body) {}

    public static final String BASE = "/api/business/1.8";
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final FakeBorzo INSTANCE = new FakeBorzo();
    private final HttpServer server;
    private final AtomicLong next = new AtomicLong(1_250_000);
    public final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
    /** Borzo orders a courier has already visited, which cannot be cancelled. */
    public final Set<Long> visited = ConcurrentHashMap.newKeySet();
    public volatile String price = "149.00";
    private volatile int failStatus;

    private FakeBorzo() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeBorzo get() {
        return INSTANCE;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + BASE;
    }

    /** The next call answers with this HTTP status and no body, as an outage would. */
    public void failNext(int status) {
        failStatus = status;
    }

    public Call last(String path) {
        synchronized (calls) {
            for (int i = calls.size() - 1; i >= 0; i--) {
                if (calls.get(i).path().endsWith(path)) {
                    return calls.get(i);
                }
            }
        }
        throw new AssertionError("Borzo was not asked " + path);
    }

    private void handle(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath().substring(BASE.length());
        JsonNode body = JSON.readTree(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String token = x.getRequestHeaders().getFirst("X-DV-Auth-Token");
        calls.add(new Call(path, token, body));
        if (failStatus != 0) {
            int s = failStatus;
            failStatus = 0;
            send(x, s, null);
            return;
        }
        if (token == null || token.startsWith("bad")) {
            send(x, 401, Map.of("is_successful", false, "errors", List.of("invalid_auth_token")));
            return;
        }
        switch (path) {
            case "/calculate-order", "/create-order" -> {
                Map<String, Object> wrong = new LinkedHashMap<>();
                JsonNode points = body.path("points");
                List<Object> pointErrors = new ArrayList<>();
                for (JsonNode p : points) {
                    String phone = p.path("contact_person").path("phone").asString("");
                    pointErrors.add(phone.matches("91[6-9]\\d{9}") ? null : Map.of("contact_person", Map.of("phone", List.of("invalid_phone"))));
                }
                if (pointErrors.stream().anyMatch(e -> e != null) || !body.hasNonNull("matter")) {
                    wrong.put("points", pointErrors);
                    send(x, 400, Map.of("is_successful", false, "errors", List.of("invalid_parameters"), "parameter_errors", wrong));
                    return;
                }
                long id = "/create-order".equals(path) ? next.incrementAndGet() : 0;
                List<Map<String, Object>> out = new ArrayList<>();
                long pointId = id * 10;
                for (JsonNode p : points) {
                    Map<String, Object> point = new LinkedHashMap<>();
                    point.put("point_id", ++pointId);
                    point.put("address", p.path("address").asString());
                    point.put("client_order_id", p.hasNonNull("client_order_id") ? p.path("client_order_id").asString() : null);
                    point.put("tracking_url", "/create-order".equals(path) ? "https://borzodelivery.com/in/track/" + pointId : null);
                    point.put("delivery", Map.of("status", "planned"));
                    out.add(point);
                }
                Map<String, Object> order = new LinkedHashMap<>();
                order.put("order_id", id);
                order.put("status", "available");
                order.put("payment_amount", price);
                order.put("delivery_fee_amount", price);
                order.put("points", out);
                order.put("courier", null);
                send(x, 200, Map.of("is_successful", true, "order", order));
            }
            case "/cancel-order" -> {
                long id = body.path("order_id").asLong();
                if (visited.contains(id)) {
                    send(x, 400, Map.of("is_successful", false, "errors", List.of("order_cannot_be_canceled")));
                } else {
                    send(x, 200, Map.of("is_successful", true, "order", Map.of("order_id", id, "status", "canceled")));
                }
            }
            default -> send(x, 404, Map.of("is_successful", false, "errors", List.of("unknown_method")));
        }
    }

    private static void send(HttpExchange x, int status, Object body) throws IOException {
        byte[] out = body == null ? new byte[0] : JSON.writeValueAsBytes(body);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
        if (out.length > 0) {
            x.getResponseBody().write(out);
        }
        x.close();
    }
}
