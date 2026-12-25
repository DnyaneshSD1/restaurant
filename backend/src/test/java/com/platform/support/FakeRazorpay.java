package com.platform.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Razorpay's API and sign-in server, in the test JVM, answering as the documented API does. Tests read what was asked
 * of it and can make the next answer of a route a failure.
 */
public final class FakeRazorpay {
    public record Call(String method, String path, String authorization, JsonNode body) {}

    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final FakeRazorpay INSTANCE = new FakeRazorpay();
    private final HttpServer server;
    private final AtomicInteger next = new AtomicInteger();
    public final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
    /** Webhook secrets the app gave Razorpay, by account ID. Tests sign events with them. */
    public final Map<String, String> webhookSecrets = new ConcurrentHashMap<>();
    /** Settlement lines by day, written yyyy-mm-dd. */
    public final Map<String, List<Map<String, Object>>> settled = new ConcurrentHashMap<>();
    private final Map<String, int[]> failures = new ConcurrentHashMap<>();
    private final Map<String, String> failureText = new ConcurrentHashMap<>();
    public volatile String refundStatus = "processed";

    private FakeRazorpay() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeRazorpay get() {
        return INSTANCE;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** The next call whose path contains {@code route} answers with this status and description. */
    public void failNext(String route, int status, String description) {
        failures.put(route, new int[] {status});
        failureText.put(route, description);
    }

    public List<Call> calls(String pathPart) {
        synchronized (calls) {
            return calls.stream().filter(c -> c.path().contains(pathPart)).toList();
        }
    }

    public Call last(String pathPart) {
        List<Call> found = calls(pathPart);
        return found.isEmpty() ? null : found.getLast();
    }

    private void handle(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        String query = x.getRequestURI().getRawQuery();
        String raw = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        JsonNode body = raw.isBlank() ? JSON.createObjectNode() : JSON.readTree(raw);
        calls.add(new Call(x.getRequestMethod(), path + (query == null ? "" : "?" + query), x.getRequestHeaders().getFirst("Authorization"), body));
        for (var f : failures.entrySet()) {
            if (path.contains(f.getKey())) {
                failures.remove(f.getKey());
                if (f.getValue()[0] >= 500) {
                    send(x, f.getValue()[0], Map.of());
                } else {
                    send(x, f.getValue()[0], Map.of("error", Map.of("code", "BAD_REQUEST_ERROR", "description", failureText.get(f.getKey()))));
                }
                return;
            }
        }
        int n = next.incrementAndGet();
        Matcher m;
        if (path.equals("/token")) {
            String account = "acc_test" + n;
            send(x, 200, Map.of("public_token", "rzp_test_oauth_" + n, "token_type", "Bearer", "expires_in", 7_776_000, "access_token", "access-" + n,
                    "refresh_token", "refresh-" + n, "razorpay_account_id", body.path("grant_type").asString().equals("refresh_token") ? "acc_same" : account));
        } else if (path.equals("/revoke")) {
            send(x, 200, Map.of("message", "Token Revoked"));
        } else if ((m = Pattern.compile("/v2/accounts/([\\w]+)/webhooks").matcher(path)).matches()) {
            webhookSecrets.put(m.group(1), body.path("secret").asString());
            send(x, 200, Map.of("id", "wh_" + n, "url", body.path("url").asString(), "active", true));
        } else if (path.equals("/v1/orders")) {
            send(x, 200, Map.of("id", "order_" + n, "amount", body.path("amount").asLong(), "currency", "INR", "receipt", body.path("receipt").asString(), "status", "created"));
        } else if (path.equals("/v1/payment_links")) {
            send(x, 200, Map.of("id", "plink_" + n, "short_url", "https://rzp.io/i/test" + n, "status", "created", "reference_id", body.path("reference_id").asString()));
        } else if (path.matches("/v1/payment_links/\\w+/cancel")) {
            send(x, 200, Map.of("status", "cancelled"));
        } else if ((m = Pattern.compile("/v1/payments/(\\w+)/refund").matcher(path)).matches()) {
            send(x, 200, Map.of("id", "rfnd_" + n, "payment_id", m.group(1), "amount", body.path("amount").asLong(), "status", refundStatus));
        } else if (path.equals("/v1/settlements/recon/combined")) {
            Map<String, String> q = new java.util.HashMap<>();
            for (String part : query.split("&")) {
                q.put(part.split("=")[0], part.split("=")[1]);
            }
            String day = q.get("year") + "-" + q.get("month") + "-" + q.get("day");
            List<Map<String, Object>> items = Integer.parseInt(q.get("skip")) > 0 ? List.of() : settled.getOrDefault(day, List.of());
            send(x, 200, Map.of("entity", "collection", "count", items.size(), "items", items));
        } else {
            send(x, 404, Map.of("error", Map.of("code", "BAD_REQUEST_ERROR", "description", "The requested URL was not found on the server.")));
        }
    }

    private static void send(HttpExchange x, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
        x.close();
    }
}
