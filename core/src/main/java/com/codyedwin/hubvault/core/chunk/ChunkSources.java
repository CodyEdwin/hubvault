package com.codyedwin.hubvault.core.chunk;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Factory and adapters for {@link ChunkSource}. */
public final class ChunkSources {
    private ChunkSources() {}

    public static ChunkSource of(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("Data is required");
        }
        return new ByteArrayChunkSource(data);
    }

    public static ChunkSource of(File file) throws IOException {
        if (file == null || !file.isFile()) {
            throw new IOException("File not found");
        }
        return of(new FileInputStream(file), file.length(), true);
    }

    public static ChunkSource of(InputStream in, long size) {
        return of(in, size, true);
    }

    /** Wraps a stream; {@code closeStream} controls whether closing closes {@code in}. */
    public static ChunkSource of(InputStream in, long size, boolean closeStream) {
        if (in == null) {
            throw new IllegalArgumentException("Stream is required");
        }
        if (size < 0) {
            throw new IllegalArgumentException("Size must not be negative");
        }
        return new InputStreamChunkSource(in, size, closeStream);
    }

    private static final class ByteArrayChunkSource implements ChunkSource {
        private final byte[] data;
        private int position;

        ByteArrayChunkSource(byte[] data) {
            this.data = data;
        }

        @Override
        public long size() {
            return data.length;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (length == 0) {
                return 0;
            }
            if (position >= data.length) {
                return -1;
            }
            int n = Math.min(length, data.length - position);
            System.arraycopy(data, position, buffer, offset, n);
            position += n;
            return n;
        }

        @Override
        public void close() {}
    }

    private static final class InputStreamChunkSource implements ChunkSource {
        private final InputStream in;
        private final long size;
        private final boolean closeStream;
        private long readSoFar;

        InputStreamChunkSource(InputStream in, long size, boolean closeStream) {
            this.in = in;
            this.size = size;
            this.closeStream = closeStream;
        }

        @Override
        public long size() {
            return size;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (readSoFar >= size) {
                return -1;
            }
            int want = (int) Math.min(length, size - readSoFar);
            int n = in.read(buffer, offset, want);
            if (n == -1) {
                return -1;
            }
            readSoFar += n;
            return n;
        }

        @Override
        public void close() throws IOException {
            if (closeStream) {
                in.close();
            }
        }
    }

    /** Convenience for tests and callers with plain byte arrays. */
    public static ChunkSource fromBytes(byte[] data) {
        return of(new ByteArrayInputStream(data), data.length);
    }
}
