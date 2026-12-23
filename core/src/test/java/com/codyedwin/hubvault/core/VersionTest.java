package com.codyedwin.hubvault.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Scaffold smoke test: proves the :core JUnit toolchain runs on the JVM. */
public class VersionTest {
    @Test
    public void protocolIsStable() {
        assertEquals("hubvault/1", Version.protocol());
    }
}
