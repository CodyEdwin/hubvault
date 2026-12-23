package com.codyedwin.hubvault.core.vault;

import java.util.concurrent.atomic.AtomicBoolean;

/** Cooperative cancellation signal checked between chunk operations. */
public interface CancellationToken {
    boolean isCancelled();

    default void throwIfCancelled() {
        if (isCancelled()) {
            throw new TransferCancelledException();
        }
    }

    CancellationToken NONE = () -> false;

    static CancellationToken of(AtomicBoolean flag) {
        return flag::get;
    }
}
