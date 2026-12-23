package com.codyedwin.hubvault.core.chunk;

import java.io.IOException;

/**
 * Reads a {@link ChunkSource} in planned chunk order with a bounded single
 * chunk buffer. Callers process one chunk at a time, so memory use is
 * {@code O(chunkSize)} regardless of file size.
 */
public final class ChunkReader {
    private final ChunkSource source;
    private final ChunkPlan plan;
    private int nextIndex;

    public ChunkReader(ChunkSource source, ChunkPlan plan) {
        if (source == null || plan == null) {
            throw new IllegalArgumentException("Source and plan are required");
        }
        this.source = source;
        this.plan = plan;
    }

    public ChunkPlan plan() {
        return plan;
    }

    public int nextIndex() {
        return nextIndex;
    }

    public boolean hasNext() {
        return nextIndex < plan.chunkCount();
    }

    /**
     * Reads the next chunk, filling exactly the planned byte length.
     *
     * @throws IOException if the source ends early, returns a premature EOF,
     *                     or has more data than the declared size
     */
    public byte[] next() throws IOException {
        if (!hasNext()) {
            throw new IOException("No more chunks");
        }
        int index = nextIndex;
        int expected = plan.sizeOf(index);
        byte[] chunk = new byte[expected];
        int filled = 0;
        while (filled < expected) {
            int n = source.read(chunk, filled, expected - filled);
            if (n == -1) {
                throw new IOException("Source ended early at chunk " + index + " ("
                        + filled + " of " + expected + " bytes)");
            }
            if (n == 0) {
                // Guard against a stuck stream returning zero forever.
                int probe = source.read(chunk, filled, 1);
                if (probe <= 0) {
                    throw new IOException("Source stalled at chunk " + index);
                }
                n = probe;
            }
            filled += n;
        }
        nextIndex++;
        return chunk;
    }

    /** Verifies the source has no trailing bytes beyond the planned size. */
    public void verifyEndOfSource() throws IOException {
        if (nextIndex != plan.chunkCount()) {
            throw new IOException("Not all chunks were read");
        }
        byte[] probe = new byte[1];
        int extra = source.read(probe, 0, 1);
        if (extra > 0) {
            throw new IOException("Source contains data beyond the declared size "
                    + plan.fileSize());
        }
    }
}
