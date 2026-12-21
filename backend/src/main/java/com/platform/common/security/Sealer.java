package com.platform.common.security;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** Encrypts small values kept for a while, such as a message waiting for a retry. Its key is derived from DATA_KEY. */
@Component
public class Sealer {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final SecretKeySpec key;

    Sealer(SecurityProperties properties) {
        this.key = new SecretKeySpec(Secrets.sha256("sealed-values:" + properties.dataKey()), "AES");
    }

    public byte[] seal(byte[] plain) {
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        byte[] sealed = run(Cipher.ENCRYPT_MODE, iv, plain);
        return ByteBuffer.allocate(12 + sealed.length).put(iv).put(sealed).array();
    }

    public byte[] open(byte[] stored) {
        return run(Cipher.DECRYPT_MODE, Arrays.copyOf(stored, 12), Arrays.copyOfRange(stored, 12, stored.length));
    }

    private byte[] run(int mode, byte[] iv, byte[] input) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, key, new GCMParameterSpec(128, iv));
            return c.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not seal or open a stored value", e);
        }
    }
}
