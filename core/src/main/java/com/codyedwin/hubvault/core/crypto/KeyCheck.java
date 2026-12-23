package com.codyedwin.hubvault.core.crypto;

import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.manifest.VaultManifest;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Local key verifier used to detect a wrong passphrase when resuming an
 * interrupted encrypted upload. It is derived from the file key and the file
 * id and stored only in the local resumable-session record (never uploaded),
 * so it reveals nothing about the passphrase or key.
 */
public final class KeyCheck {
    private KeyCheck() {}

    /** Hex HMAC-SHA256(key, "hubvault/1:keycheck:<fileId>"). */
    public static String compute(KeyMaterial key, FileId fileId) {
        if (key == null || fileId == null) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "Key and file id are required");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.internalBytes(), "HmacSHA256"));
            byte[] out = mac.doFinal((VaultManifest.FORMAT + ":keycheck:" + fileId)
                    .getBytes(StandardCharsets.UTF_8));
            return hex(out);
        } catch (GeneralSecurityException e) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "HmacSHA256 is unavailable", e);
        }
    }

    /** Constant-time comparison of a stored verifier with the derived key. */
    public static boolean matches(String expectedHex, KeyMaterial key, FileId fileId) {
        if (expectedHex == null) {
            return false;
        }
        String actual = compute(key, fileId);
        return java.security.MessageDigest.isEqual(
                expectedHex.getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII));
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xf, 16));
            sb.append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }
}
