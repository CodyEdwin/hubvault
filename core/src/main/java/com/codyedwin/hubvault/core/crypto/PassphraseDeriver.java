package com.codyedwin.hubvault.core.crypto;

import com.codyedwin.hubvault.core.manifest.EncryptionSpec;

import java.security.GeneralSecurityException;
import java.security.spec.InvalidKeySpecException;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * PBKDF2-HMAC-SHA256 key derivation. HubVault files use 210,000 iterations
 * with a random 16-byte salt recorded in the manifest. The passphrase itself
 * is never stored, logged or uploaded.
 */
public final class PassphraseDeriver {
    public static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final int KEY_BITS = 256;

    private PassphraseDeriver() {}

    /** Derives a key for the manifest's recorded parameters. */
    public static KeyMaterial deriveForSpec(char[] passphrase, EncryptionSpec spec) {
        if (spec == null) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Encryption metadata is missing");
        }
        return derive(passphrase, spec.salt(), spec.iterations());
    }

    /**
     * Derives a 256-bit key with PBKDF2-HMAC-SHA256.
     *
     * @param passphrase non-empty passphrase; the caller remains responsible
     *                   for wiping its char array after use
     * @param salt       per-file salt (16 bytes for HubVault)
     * @param iterations positive iteration count (210,000 for HubVault)
     */
    public static KeyMaterial derive(char[] passphrase, byte[] salt, int iterations) {
        if (passphrase == null || passphrase.length == 0) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Passphrase is required for encrypted files");
        }
        if (salt == null || salt.length == 0) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Encryption salt is missing");
        }
        if (iterations <= 0) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "PBKDF2 iteration count must be positive");
        }
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, iterations, KEY_BITS);
        byte[] encoded = null;
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(ALGORITHM);
            encoded = factory.generateSecret(spec).getEncoded();
            return new KeyMaterial(encoded);
        } catch (InvalidKeySpecException e) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Invalid PBKDF2 parameters", e);
        } catch (GeneralSecurityException e) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "PBKDF2-HMAC-SHA256 is unavailable", e);
        } finally {
            spec.clearPassword();
            Zeroize.wipe(encoded);
        }
    }
}
