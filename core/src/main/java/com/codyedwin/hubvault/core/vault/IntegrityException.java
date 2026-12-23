package com.codyedwin.hubvault.core.vault;

/** Thrown when downloaded data fails size, chunk SHA-256 or whole-file SHA-256 checks. */
public class IntegrityException extends VaultException {
    private static final long serialVersionUID = 1L;

    public IntegrityException(String message) {
        super(Code.INTEGRITY, message);
    }
}
