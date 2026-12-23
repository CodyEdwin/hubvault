package com.codyedwin.hubvault.core.chunk;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** SHA-256 helpers producing lowercase hex digests. */
public final class Sha256 {
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final int BUFFER_SIZE = 32 * 1024;

    private Sha256() {}

    public static byte[] digest(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("Data is required");
        }
        MessageDigest md = newDigest();
        md.update(data);
        return md.digest();
    }

    public static byte[] digest(byte[] data, int offset, int length) {
        if (data == null || offset < 0 || length < 0 || offset + length > data.length) {
            throw new IllegalArgumentException("Invalid digest slice");
        }
        MessageDigest md = newDigest();
        md.update(data, offset, length);
        return md.digest();
    }

    public static String hash(byte[] data) {
        return hex(digest(data));
    }

    public static String hash(byte[] data, int offset, int length) {
        return hex(digest(data, offset, length));
    }

    /** Streams an input stream to its SHA-256 hex digest without closing it. */
    public static String hash(InputStream in) throws IOException {
        if (in == null) {
            throw new IllegalArgumentException("Stream is required");
        }
        MessageDigest md = newDigest();
        byte[] buf = new byte[BUFFER_SIZE];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (n > 0) {
                md.update(buf, 0, n);
            }
        }
        return hex(md.digest());
    }

    public static String hex(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("Bytes are required");
        }
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0f];
        }
        return new String(out);
    }

    /** Constant-time comparison of two digests (null-safe, false on length mismatch). */
    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.US_ASCII),
                b.getBytes(StandardCharsets.US_ASCII));
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
