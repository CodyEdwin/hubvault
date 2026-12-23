package com.codyedwin.hubvault.core;

/**
 * Compile-time identity for the pure-Java core. Replaced by the real manifest
 * and protocol code during the build; exists so the scaffold compiles and the
 * JUnit toolchain is verified end to end.
 */
public final class Version {
    private Version() {}

    public static final String PROTOCOL = "hubvault/1";

    public static String protocol() {
        return PROTOCOL;
    }
}
