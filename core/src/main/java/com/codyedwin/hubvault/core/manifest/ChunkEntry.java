package com.codyedwin.hubvault.core.manifest;

import java.util.Objects;
import java.util.regex.Pattern;

/** One chunk entry in a v1 manifest. Sizes are plaintext sizes. */
public final class ChunkEntry {
    public static final int SHA256_HEX_LENGTH = 64;
    public static final int BLOB_SHA_LENGTH = 40;
    private static final Pattern LOWER_HEX_40 = Pattern.compile("\\A[0-9a-f]{40}\\z");
    private static final Pattern LOWER_HEX_64 = Pattern.compile("\\A[0-9a-f]{64}\\z");

    private final int index;
    private final long size;
    private final String sha256;
    private final String blob;

    public ChunkEntry(int index, long size, String sha256, String blob) {
        if (index < 0) {
            throw new ManifestException("Chunk index must not be negative");
        }
        if (size < 0) {
            throw new ManifestException("Chunk size must not be negative");
        }
        if (sha256 == null || !LOWER_HEX_64.matcher(sha256).matches()) {
            throw new ManifestException("Chunk sha256 must be 64 lowercase hex characters");
        }
        if (blob == null || !LOWER_HEX_40.matcher(blob).matches()) {
            throw new ManifestException("Chunk blob must be a 40-character Git blob SHA");
        }
        this.index = index;
        this.size = size;
        this.sha256 = sha256;
        this.blob = blob;
    }

    public int index() {
        return index;
    }

    public long size() {
        return size;
    }

    public String sha256() {
        return sha256;
    }

    public String blob() {
        return blob;
    }

    public static boolean isLowerHexSha256(String value) {
        return value != null && LOWER_HEX_64.matcher(value).matches();
    }

    public static boolean isLowerHexBlob(String value) {
        return value != null && LOWER_HEX_40.matcher(value).matches();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ChunkEntry)) {
            return false;
        }
        ChunkEntry c = (ChunkEntry) other;
        return index == c.index && size == c.size && sha256.equals(c.sha256)
                && blob.equals(c.blob);
    }

    @Override
    public int hashCode() {
        return Objects.hash(index, size, sha256, blob);
    }

    @Override
    public String toString() {
        return "ChunkEntry{" + index + " size=" + size + " sha256=" + sha256
                + " blob=" + blob + "}";
    }
}
