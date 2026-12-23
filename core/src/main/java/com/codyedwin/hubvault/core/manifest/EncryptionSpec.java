package com.codyedwin.hubvault.core.manifest;

import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Encryption parameters recorded in a v1 manifest. The passphrase is never
 * stored; it is re-derived with PBKDF2-HMAC-SHA256 using the per-file salt.
 */
public final class EncryptionSpec {
    public static final String ALG = "AES-256-GCM";
    public static final String KDF = "PBKDF2WithHmacSHA256";
    public static final int ITERATIONS = 210_000;
    public static final int SALT_BYTES = 16;
    public static final int NONCE_PREFIX_BYTES = 8;
    public static final int TAG_BITS = 128;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final String alg;
    private final String kdf;
    private final int iterations;
    private final byte[] salt;
    private final byte[] noncePrefix;
    private final int tagBits;

    public EncryptionSpec(String alg, String kdf, int iterations, byte[] salt,
                          byte[] noncePrefix, int tagBits) {
        if (!ALG.equals(alg)) {
            throw new ManifestException("Unsupported encryption algorithm: " + alg);
        }
        if (!KDF.equals(kdf)) {
            throw new ManifestException("Unsupported key derivation function: " + kdf);
        }
        if (iterations != ITERATIONS) {
            throw new ManifestException("Unsupported PBKDF2 iteration count: " + iterations);
        }
        if (tagBits != TAG_BITS) {
            throw new ManifestException("Unsupported GCM tag length: " + tagBits);
        }
        if (salt == null || salt.length != SALT_BYTES) {
            throw new ManifestException("Encryption salt must be " + SALT_BYTES + " bytes");
        }
        if (noncePrefix == null || noncePrefix.length != NONCE_PREFIX_BYTES) {
            throw new ManifestException(
                    "Encryption nonce prefix must be " + NONCE_PREFIX_BYTES + " bytes");
        }
        this.alg = alg;
        this.kdf = kdf;
        this.iterations = iterations;
        this.salt = salt.clone();
        this.noncePrefix = noncePrefix.clone();
        this.tagBits = tagBits;
    }

    /** Generates a fresh spec with random 16-byte salt and 8-byte nonce prefix. */
    public static EncryptionSpec createRandom() {
        byte[] salt = new byte[SALT_BYTES];
        byte[] nonce = new byte[NONCE_PREFIX_BYTES];
        RANDOM.nextBytes(salt);
        RANDOM.nextBytes(nonce);
        return new EncryptionSpec(ALG, KDF, ITERATIONS, salt, nonce, TAG_BITS);
    }

    public String alg() {
        return alg;
    }

    public String kdf() {
        return kdf;
    }

    public int iterations() {
        return iterations;
    }

    public byte[] salt() {
        return salt.clone();
    }

    public byte[] noncePrefix() {
        return noncePrefix.clone();
    }

    public int tagBits() {
        return tagBits;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof EncryptionSpec)) {
            return false;
        }
        EncryptionSpec e = (EncryptionSpec) other;
        return iterations == e.iterations && tagBits == e.tagBits && alg.equals(e.alg)
                && kdf.equals(e.kdf) && Arrays.equals(salt, e.salt)
                && Arrays.equals(noncePrefix, e.noncePrefix);
    }

    @Override
    public int hashCode() {
        int result = alg.hashCode();
        result = 31 * result + kdf.hashCode();
        result = 31 * result + iterations;
        result = 31 * result + Arrays.hashCode(salt);
        result = 31 * result + Arrays.hashCode(noncePrefix);
        result = 31 * result + tagBits;
        return result;
    }

    @Override
    public String toString() {
        return "EncryptionSpec{" + alg + " " + kdf + " i=" + iterations
                + " salt=" + salt.length + "B noncePrefix=" + noncePrefix.length
                + "B tag=" + tagBits + "}";
    }
}
