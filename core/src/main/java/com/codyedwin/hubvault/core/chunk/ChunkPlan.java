package com.codyedwin.hubvault.core.chunk;

import com.codyedwin.hubvault.core.layout.RepoLayout;

import java.util.Objects;

/**
 * Immutable chunk plan for a file: chunk size, chunk count, and the plaintext
 * size and byte offset of every chunk. An empty file has exactly one
 * zero-byte chunk so encrypted empty files still carry a GCM tag.
 */
public final class ChunkPlan {
    private final long fileSize;
    private final int chunkSize;
    private final int chunkCount;

    private ChunkPlan(long fileSize, int chunkSize, int chunkCount) {
        this.fileSize = fileSize;
        this.chunkSize = chunkSize;
        this.chunkCount = chunkCount;
    }

    public static ChunkPlan forFile(long fileSize, int chunkSize) {
        if (fileSize < 0) {
            throw new IllegalArgumentException("File size must not be negative");
        }
        ChunkSize.requireAllowed(chunkSize);
        int count = ChunkSize.chunkCount(fileSize, chunkSize);
        if (count > RepoLayout.MAX_CHUNKS) {
            throw new IllegalArgumentException(
                    "File needs " + count + " chunks; maximum is " + RepoLayout.MAX_CHUNKS);
        }
        return new ChunkPlan(fileSize, chunkSize, count);
    }

    public long fileSize() {
        return fileSize;
    }

    public int chunkSize() {
        return chunkSize;
    }

    public int chunkCount() {
        return chunkCount;
    }

    /** Plaintext byte length of chunk {@code index}. */
    public int sizeOf(int index) {
        checkIndex(index);
        if (fileSize == 0) {
            return 0;
        }
        if (index < chunkCount - 1) {
            return chunkSize;
        }
        return (int) (fileSize - (long) (chunkCount - 1) * chunkSize);
    }

    /** Starting plaintext byte offset of chunk {@code index}. */
    public long offsetOf(int index) {
        checkIndex(index);
        return (long) index * chunkSize;
    }

    public void checkIndex(int index) {
        if (index < 0 || index >= chunkCount) {
            throw new IllegalArgumentException(
                    "Chunk index " + index + " out of range 0.." + (chunkCount - 1));
        }
    }

    /** Confirms that a file size, chunk size and count agree with this plan. */
    public void requireConsistent(long otherFileSize, int otherChunkSize, int otherCount) {
        if (otherFileSize != fileSize || otherChunkSize != chunkSize
                || otherCount != chunkCount) {
            throw new IllegalArgumentException("Chunk plan mismatch");
        }
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ChunkPlan)) {
            return false;
        }
        ChunkPlan p = (ChunkPlan) other;
        return fileSize == p.fileSize && chunkSize == p.chunkSize && chunkCount == p.chunkCount;
    }

    @Override
    public int hashCode() {
        return Objects.hash(fileSize, chunkSize, chunkCount);
    }

    @Override
    public String toString() {
        return "ChunkPlan{size=" + fileSize + " chunkSize=" + chunkSize
                + " count=" + chunkCount + "}";
    }
}
