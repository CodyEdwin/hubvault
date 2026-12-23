package com.codyedwin.hubvault.core.vault;

/** Thrown when a manifest path or object does not exist on the branch. */
public class ItemNotFoundException extends VaultException {
    private static final long serialVersionUID = 1L;

    public ItemNotFoundException(String message) {
        super(Code.NOT_FOUND, message);
    }
}
