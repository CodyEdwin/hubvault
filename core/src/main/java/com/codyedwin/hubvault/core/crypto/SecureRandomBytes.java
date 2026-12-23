package com.codyedwin.hubvault.core.crypto;

/** Cryptographically secure random byte helpers. */
public final class SecureRandomBytes {
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    private SecureRandomBytes() {}

    public static byte[] random(int length) {
        if (length < 0 || length > 1024 * 1024) {
            throw new IllegalArgumentException("Invalid random length");
        }
        byte[] out = new byte[length];
        RANDOM.nextBytes(out);
        return out;
    }

    public static void fill(byte[] target) {
        if (target == null) {
            throw new IllegalArgumentException("Target is required");
        }
        RANDOM.nextBytes(target);
    }
}
