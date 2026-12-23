package com.codyedwin.hubvault.core.vault;

/** Typed vault operation failure taxonomy shared by core and app. */
public class VaultException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Code {
        /** The requested file id has no manifest on the branch. */
        NOT_FOUND,
        /** Chunk or whole-file digest/size mismatch. */
        INTEGRITY,
        /** Encryption/decryption failure (wrong passphrase or tampered data). */
        ENCRYPTION,
        /** Operation was cancelled or paused. */
        CANCELLED,
        /** Invalid arguments or inconsistent session/source. */
        INVALID_INPUT,
        /** Local I/O failure while reading the source or writing the sink. */
        IO,
        /** Repository tree cannot be listed safely (e.g. truncated by GitHub). */
        STORAGE
    }

    private final Code code;

    public VaultException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public VaultException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
