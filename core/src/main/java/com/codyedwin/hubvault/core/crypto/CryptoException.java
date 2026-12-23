package com.codyedwin.hubvault.core.crypto;

/** Typed failure for key derivation and AES-GCM encryption/decryption. */
public class CryptoException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Code {
        INVALID_PARAMETERS,
        ENCRYPTION_FAILED,
        /** GCM authentication failed: wrong passphrase or corrupted/tampered data. */
        WRONG_PASSPHRASE_OR_TAMPERED,
        DECRYPTION_FAILED,
        KEY_DESTROYED
    }

    private final Code code;

    public CryptoException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public CryptoException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
