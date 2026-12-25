package com.platform.common.payments;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where Razorpay is and the platform's own credentials, all from the environment. Empty values switch the matching
 * feature off honestly: without a key, subscription invoices are paid by bank transfer; without a partner client,
 * restaurants cannot connect their accounts yet.
 */
@ConfigurationProperties("platform.razorpay")
public record RazorpayProperties(String apiBase, String authBase, String keyId, String keySecret, String webhookSecret,
                                 String oauthClientId, String oauthClientSecret, String oauthMode) {
    public RazorpayProperties {
        apiBase = apiBase == null || apiBase.isBlank() ? "https://api.razorpay.com" : apiBase;
        authBase = authBase == null || authBase.isBlank() ? "https://auth.razorpay.com" : authBase;
        oauthMode = "live".equals(oauthMode) ? "live" : "test";
    }

    /** The platform can take subscription payments online. */
    public boolean platformAccount() {
        return present(keyId) && present(keySecret) && present(webhookSecret);
    }

    /** Restaurants can connect their own accounts. */
    public boolean partner() {
        return present(oauthClientId) && present(oauthClientSecret);
    }

    public Razorpay.Key platformKey() {
        return new Razorpay.Key(keyId, keySecret);
    }

    @Override
    public String toString() {
        return "RazorpayProperties[" + apiBase + ", platform account " + platformAccount() + ", partner " + partner() + "]";
    }

    private static boolean present(String s) {
        return s != null && !s.isBlank();
    }
}
