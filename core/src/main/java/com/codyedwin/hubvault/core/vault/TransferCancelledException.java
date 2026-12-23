package com.codyedwin.hubvault.core.vault;

/** Thrown when a transfer is cancelled or paused via its cancellation token. */
public class TransferCancelledException extends VaultException {
    private static final long serialVersionUID = 1L;

    public TransferCancelledException() {
        super(Code.CANCELLED, "Transfer cancelled");
    }
}
