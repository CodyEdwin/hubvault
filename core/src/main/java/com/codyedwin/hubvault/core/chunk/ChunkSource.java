package com.codyedwin.hubvault.core.chunk;

import java.io.Closeable;
import java.io.IOException;

/**
 * Sequential source of plaintext bytes with a known total size. Platform
 * adapters in {@code :app} wrap SAF streams; core reads fixed-size chunks in
 * order and never buffers the whole file.
 */
public interface ChunkSource extends Closeable {
    /** Total plaintext size in bytes (same value the upload declares). */
    long size();

    /**
     * Reads up to {@code length} bytes into {@code buffer}. Returns -1 at end
     * of stream; a shorter read before EOF is allowed and handled by readers.
     */
    int read(byte[] buffer, int offset, int length) throws IOException;
}
