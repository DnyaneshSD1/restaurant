package com.platform.common.payments;

import com.platform.common.security.Secrets;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Razorpay's REST API, for the platform's own account (subscriptions) and for each restaurant's account (through the
 * token from Razorpay's sign-in). Keys, secrets and tokens are never logged: errors carry Razorpay's description only.
 */
@Component
public class Razorpay {
    private static final Logger log = LoggerFactory.getLogger(Razorpay.class);

    /** How to sign a call: the platform's key and secret, or a restaurant's access token. */
    public sealed interface Auth permits Key, Token {}

    public record Key(String id, String secret) implements Auth {
        @Override
        public String toString() {
            return "Key[" + id + "]";
        }
    }

    public record Token(String accessToken) implements Auth {
        @Override
        public String toString() {
            return "Token[hidden]";
        }
    }

    public record Tokens(String accessToken, String refreshToken, String publicToken, String accountId, long expiresInSeconds) {
        @Override
        public String toString() {
            return "Tokens[" + accountId + "]";
        }
    }

    public record Link(String id, String shortUrl) {}

    public record RefundMade(String id, String status) {}

    /** A refusal or outage at Razorpay. {@code status} is Razorpay's HTTP status, or 0 when it could not be reached. */
    public static class Failure extends RuntimeException {
        private final int status;

        public Failure(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }

        public boolean refused() {
            return status >= 400 && status < 500;
        }

        public ApiException toApi() {
            return refused() ? new ApiException(ErrorCode.VALIDATION_FAILED, "Razorpay refused this: " + getMessage())
                    : new ApiException(ErrorCode.UNAVAILABLE, "Razorpay could not be reached. Nothing was charged; please try again.");
        }
    }

    private final RazorpayProperties properties;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().proxy(java.net.ProxySelector.getDefault()).connectTimeout(Duration.ofSeconds(5)).build();

    Razorpay(RazorpayProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
    }

    public RazorpayProperties properties() {
        return properties;
    }

    // ---- payments

    /** An order for Checkout. {@code receipt} is ours and shows in Razorpay's dashboard. */
    public String createOrder(Auth auth, long amountPaise, String receipt, Map<String, String> notes) {
        Map<String, Object> body = new LinkedHashMap<>(Map.of("amount", amountPaise, "currency", "INR", "receipt", receipt));
        body.put("notes", notes);
        return call(auth, "POST", "/v1/orders", body).path("id").asString();
    }

    public Link createPaymentLink(Auth auth, long amountPaise, String referenceId, String description, String phone, long expireBy, Map<String, String> notes) {
        return createPaymentLink(auth, amountPaise, referenceId, description, phone, expireBy, notes, null);
    }

    /** With a return address, Razorpay sends the payer back there after paying. Our record changes only by the signed webhook. */
    public Link createPaymentLink(Auth auth, long amountPaise, String referenceId, String description, String phone, long expireBy, Map<String, String> notes, String returnTo) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", amountPaise);
        body.put("currency", "INR");
        body.put("reference_id", referenceId);
        body.put("description", description);
        body.put("expire_by", expireBy);
        body.put("reminder_enable", false);
        if (phone != null) {
            body.put("customer", Map.of("contact", phone));
            body.put("notify", Map.of("sms", true, "email", false));
        } else {
            body.put("notify", Map.of("sms", false, "email", false));
        }
        body.put("notes", notes);
        if (returnTo != null) {
            body.put("callback_url", returnTo);
            body.put("callback_method", "get");
        }
        JsonNode r = call(auth, "POST", "/v1/payment_links", body);
        return new Link(r.path("id").asString(), r.path("short_url").asString());
    }

    public void cancelPaymentLink(Auth auth, String linkId) {
        call(auth, "POST", "/v1/payment_links/" + encode(linkId) + "/cancel", Map.of());
    }

    public RefundMade refund(Auth auth, String paymentId, long amountPaise, String receipt, Map<String, String> notes) {
        Map<String, Object> body = new LinkedHashMap<>(Map.of("amount", amountPaise, "speed", "normal", "receipt", receipt));
        body.put("notes", notes);
        JsonNode r = call(auth, "POST", "/v1/payments/" + encode(paymentId) + "/refund", body);
        return new RefundMade(r.path("id").asString(), r.path("status").asString());
    }

    /** Every settled payment, refund and adjustment of one day, page by page. */
    public List<JsonNode> settledOn(Auth auth, int year, int month, int day) {
        List<JsonNode> all = new ArrayList<>();
        for (int skip = 0; ; skip += 100) {
            JsonNode page = call(auth, "GET", "/v1/settlements/recon/combined?year=%d&month=%02d&day=%02d&count=100&skip=%d".formatted(year, month, day, skip), null);
            page.path("items").forEach(all::add);
            if (page.path("items").size() < 100) {
                return all;
            }
        }
    }

    // ---- connecting a restaurant's own account (Razorpay partner sign-in)

    public String authorizeUrl(String state, String redirectUri) {
        return properties.authBase() + "/authorize?response_type=code&client_id=" + encode(properties.oauthClientId()) + "&redirect_uri=" + encode(redirectUri)
                + "&scope=read_write&state=" + encode(state);
    }

    public Tokens exchange(String code, String redirectUri) {
        return tokens(Map.of("client_id", properties.oauthClientId(), "client_secret", properties.oauthClientSecret(), "grant_type", "authorization_code",
                "redirect_uri", redirectUri, "code", code, "mode", properties.oauthMode()));
    }

    public Tokens refresh(String refreshToken) {
        return tokens(Map.of("client_id", properties.oauthClientId(), "client_secret", properties.oauthClientSecret(), "grant_type", "refresh_token",
                "refresh_token", refreshToken));
    }

    public void revoke(String accessToken) {
        send(HttpRequest.newBuilder(URI.create(properties.authBase() + "/revoke")), "POST",
                Map.of("client_id", properties.oauthClientId(), "client_secret", properties.oauthClientSecret(), "token_type_hint", "access_token", "token", accessToken));
    }

    /** Points the restaurant's payment events at its own address here, signed with a secret only we and Razorpay know. */
    public String createWebhook(Auth auth, String accountId, String url, String secret, List<String> events) {
        Map<String, Object> body = new LinkedHashMap<>(Map.of("url", url, "secret", secret));
        body.put("events", events);
        return call(auth, "POST", "/v2/accounts/" + encode(accountId) + "/webhooks", body).path("id").asString();
    }

    private Tokens tokens(Map<String, Object> body) {
        JsonNode r = send(HttpRequest.newBuilder(URI.create(properties.authBase() + "/token")), "POST", body);
        return new Tokens(r.path("access_token").asString(), r.path("refresh_token").asString(), r.path("public_token").asString(),
                r.path("razorpay_account_id").asString(), r.path("expires_in").asLong(7_776_000));
    }

    // ---- signatures

    /** Razorpay signs a webhook's raw body with the webhook's secret: HMAC-SHA256, hex. */
    public static boolean validWebhook(String body, String signature, String secret) {
        return secret != null && !secret.isEmpty() && signature != null && same(hex(secret, body), signature);
    }

    /** Checkout signs "order|payment" with the key secret. */
    public static boolean validCheckout(String orderId, String paymentId, String signature, String keySecret) {
        return keySecret != null && !keySecret.isEmpty() && signature != null && same(hex(keySecret, orderId + "|" + paymentId), signature);
    }

    public static String hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String newWebhookSecret() {
        return Secrets.token();
    }

    private static boolean same(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    // ---- transport

    private JsonNode call(Auth auth, String method, String path, Object body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(properties.apiBase() + path));
        switch (auth) {
            case Key k -> request.header("Authorization", "Basic " + Base64.getEncoder().encodeToString((k.id() + ":" + k.secret()).getBytes(StandardCharsets.UTF_8)));
            case Token t -> request.header("Authorization", "Bearer " + t.accessToken());
        }
        return send(request, method, body);
    }

    private JsonNode send(HttpRequest.Builder request, String method, Object body) {
        request.timeout(Duration.ofSeconds(15)).header("Accept", "application/json");
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            log.warn("Razorpay could not be reached: {}", e.toString());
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
        if (response.statusCode() >= 300) {
            String description = parsed.path("error").path("description").asString(parsed.path("error_description").asString("status " + response.statusCode()));
            log.warn("Razorpay answered {} to {} {}: {}", response.statusCode(), method, request.build().uri().getPath(), description);
            throw new Failure(response.statusCode(), description);
        }
        return parsed;
    }

    private static String encode(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }
}
