package com.codyedwin.hubvault.core.layout;

/** Typed validation failure for vault coordinates, file ids and paths. */
public class LayoutException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public LayoutException(String message) {
        super(message);
    }

    public LayoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
