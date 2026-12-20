package com.platform.support;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** An authenticator app, written separately from the server's code so that a shared mistake would show. */
public final class Authenticator {
    private Authenticator() {}

    /** @param stepsAhead a code can be used once, so a second one must come from the next 30 seconds */
    public static String code(String base32, int stepsAhead) {
        try {
            ByteArrayOutputStream key = new ByteArrayOutputStream();
            long buffer = 0;
            int bits = 0;
            for (char c : base32.toCharArray()) {
                buffer = buffer << 5 | "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c);
                bits += 5;
                if (bits >= 8) {
                    bits -= 8;
                    key.write((int) (buffer >> bits) & 0xff);
                }
            }
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key.toByteArray(), "RAW"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(System.currentTimeMillis() / 30_000 + stepsAhead).array());
            int o = h[19] & 15;
            int value = (h[o] & 127) << 24 | (h[o + 1] & 255) << 16 | (h[o + 2] & 255) << 8 | h[o + 3] & 255;
            return String.format("%06d", value % 1_000_000);
        } catch (java.security.GeneralSecurityException e) {
            throw new AssertionError(e);
        }
    }
}
