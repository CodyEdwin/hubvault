package com.codyedwin.hubvault.core;

/** Compile-time identity for the pure-Java core. */
public final class Version {
    private Version() {}

    public static final String PROTOCOL = "hubvault/1";
    public static final String VERSION = "0.1.0";

    public static String protocol() {
        return PROTOCOL;
    }
}
