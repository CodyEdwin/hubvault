package com.codyedwin.hubvault.core.crypto;

/** Best-effort zeroization of secret buffers. */
public final class Zeroize {
    private Zeroize() {}

    public static void wipe(byte[] bytes) {
        if (bytes != null) {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }

    public static void wipe(char[] chars) {
        if (chars != null) {
            java.util.Arrays.fill(chars, '\0');
        }
    }
}
