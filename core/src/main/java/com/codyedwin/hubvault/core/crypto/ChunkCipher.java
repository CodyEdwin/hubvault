package com.codyedwin.hubvault.core.crypto;

import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.RepoLayout;
import com.codyedwin.hubvault.core.manifest.EncryptionSpec;
import com.codyedwin.hubvault.core.manifest.VaultManifest;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM per-chunk cipher.
 *
 * <p>Wire construction (see docs/PROTOCOL.md):</p>
 * <ul>
 *   <li>IV = 8-byte noncePrefix || uint32 big-endian chunk index (12 bytes)</li>
 *   <li>AAD = UTF-8 of {@code "hubvault/1:<fileId>:<index>"}</li>
 *   <li>ciphertext = AES-GCM ciphertext || 16-byte authentication tag</li>
 * </ul>
 */
public final class ChunkCipher {
    public static final int TAG_BYTES = EncryptionSpec.TAG_BITS / 8;
    public static final int NONCE_PREFIX_BYTES = EncryptionSpec.NONCE_PREFIX_BYTES;
    public static final int IV_BYTES = 12;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String KEY_ALGORITHM = "AES";

    private ChunkCipher() {}

    /** Builds the 12-byte GCM IV for a chunk. */
    public static byte[] iv(byte[] noncePrefix, int chunkIndex) {
        if (noncePrefix == null || noncePrefix.length != NONCE_PREFIX_BYTES) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Nonce prefix must be " + NONCE_PREFIX_BYTES + " bytes");
        }
        try {
            RepoLayout.validateChunkIndex(chunkIndex);
        } catch (com.codyedwin.hubvault.core.layout.LayoutException e) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Chunk index out of range", e);
        }
        byte[] iv = new byte[IV_BYTES];
        System.arraycopy(noncePrefix, 0, iv, 0, NONCE_PREFIX_BYTES);
        iv[8] = (byte) (chunkIndex >>> 24);
        iv[9] = (byte) (chunkIndex >>> 16);
        iv[10] = (byte) (chunkIndex >>> 8);
        iv[11] = (byte) chunkIndex;
        return iv;
    }

    /** Additional authenticated data binding the file id, chunk index and protocol. */
    public static byte[] aad(FileId fileId, int chunkIndex) {
        if (fileId == null) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "File id is required for chunk authentication");
        }
        try {
            RepoLayout.validateChunkIndex(chunkIndex);
        } catch (com.codyedwin.hubvault.core.layout.LayoutException e) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Chunk index out of range", e);
        }
        String text = VaultManifest.FORMAT + ":" + fileId + ":" + chunkIndex;
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Encrypts one plaintext chunk, returning {@code plaintext.length + 16} bytes
     * (ciphertext followed by the GCM tag). The same key, nonce prefix and index
     * always produce identical bytes, which makes resumed uploads reproducible.
     */
    public static byte[] encrypt(byte[] plaintext, KeyMaterial key, byte[] noncePrefix,
                                 FileId fileId, int chunkIndex) {
        if (plaintext == null) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Plaintext chunk is missing");
        }
        requireKey(key);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(key),
                    new GCMParameterSpec(EncryptionSpec.TAG_BITS, iv(noncePrefix, chunkIndex)));
            cipher.updateAAD(aad(fileId, chunkIndex));
            return cipher.doFinal(plaintext);
        } catch (GeneralSecurityException e) {
            throw new CryptoException(CryptoException.Code.ENCRYPTION_FAILED,
                    "AES-256-GCM encryption failed", e);
        }
    }

    /**
     * Decrypts and authenticates one chunk. Throws
     * {@link CryptoException.Code#WRONG_PASSPHRASE_OR_TAMPERED} when the GCM tag
     * does not verify, which happens on a wrong passphrase, tampered/corrupted
     * ciphertext or mismatched file id/index.
     */
    public static byte[] decrypt(byte[] ciphertext, KeyMaterial key, byte[] noncePrefix,
                                 FileId fileId, int chunkIndex) {
        if (ciphertext == null) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Ciphertext chunk is missing");
        }
        if (ciphertext.length < TAG_BYTES) {
            throw new CryptoException(CryptoException.Code.WRONG_PASSPHRASE_OR_TAMPERED,
                    "Chunk authentication failed: ciphertext is shorter than the GCM tag");
        }
        requireKey(key);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey(key),
                    new GCMParameterSpec(EncryptionSpec.TAG_BITS, iv(noncePrefix, chunkIndex)));
            cipher.updateAAD(aad(fileId, chunkIndex));
            return cipher.doFinal(ciphertext);
        } catch (AEADBadTagException e) {
            throw new CryptoException(CryptoException.Code.WRONG_PASSPHRASE_OR_TAMPERED,
                    "Wrong passphrase or tampered data: GCM authentication failed", e);
        } catch (GeneralSecurityException e) {
            throw new CryptoException(CryptoException.Code.DECRYPTION_FAILED,
                    "AES-256-GCM decryption failed", e);
        }
    }

    private static void requireKey(KeyMaterial key) {
        if (key == null) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Encryption key is missing");
        }
        if (key.isDestroyed()) {
            throw new CryptoException(CryptoException.Code.KEY_DESTROYED,
                    "Encryption key material has been wiped");
        }
    }

    private static SecretKeySpec secretKey(KeyMaterial key) {
        // SecretKeySpec copies the key bytes; the KeyMaterial remains the owner.
        return new SecretKeySpec(key.internalBytes(), KEY_ALGORITHM);
    }
}
