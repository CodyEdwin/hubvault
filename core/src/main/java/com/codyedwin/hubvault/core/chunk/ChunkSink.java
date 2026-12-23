package com.codyedwin.hubvault.core.chunk;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Destination for reassembled plaintext bytes. {@link #finish()} commits the
 * output; {@link #abort()} must discard any partial output so a failed
 * download never leaves a truncated file behind.
 */
public interface ChunkSink extends Closeable {
    void write(byte[] buffer, int offset, int length) throws IOException;

    /** Commits and closes the destination. */
    void finish() throws IOException;

    /** Discards partial output and closes underlying resources (best effort). */
    void abort();

    @Override
    default void close() throws IOException {
        finish();
    }

    /** File-backed sink useful for headless downloads and tests. */
    final class FileSink implements ChunkSink {
        private final java.io.File file;
        private final OutputStream out;
        private final boolean deleteOnAbort;
        private boolean finished;
        private boolean aborted;

        public FileSink(java.io.File file) throws IOException {
            this(file, true);
        }

        public FileSink(java.io.File file, boolean deleteOnAbort) throws IOException {
            if (file == null) {
                throw new IOException("Destination file is required");
            }
            this.file = file;
            this.out = new java.io.FileOutputStream(file);
            this.deleteOnAbort = deleteOnAbort;
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            if (finished || aborted) {
                throw new IOException("Sink is closed");
            }
            out.write(buffer, offset, length);
        }

        @Override
        public void finish() throws IOException {
            if (finished) {
                return;
            }
            if (aborted) {
                throw new IOException("Sink was aborted");
            }
            finished = true;
            out.flush();
            out.close();
        }

        @Override
        public void abort() {
            if (finished || aborted) {
                return;
            }
            aborted = true;
            try {
                out.close();
            } catch (IOException ignored) {
                // best effort cleanup below
            }
            if (deleteOnAbort) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }
}
