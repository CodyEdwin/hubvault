package com.codyedwin.hubvault.saf;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;

import com.codyedwin.hubvault.core.chunk.ChunkSink;
import com.codyedwin.hubvault.core.chunk.ChunkSource;
import com.codyedwin.hubvault.core.chunk.ChunkSources;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** SAF-backed chunk source/sink adapters for uploads and downloads. */
public final class SafStreams {
    private SafStreams() {}

    public static ChunkSource openSource(Context context, Uri uri, long declaredSize)
            throws IOException {
        InputStream in = context.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("Cannot open the selected document for reading");
        }
        return ChunkSources.of(in, declaredSize, true);
    }

    public static ChunkSink openSink(Context context, Uri uri) throws IOException {
        return new SafSink(context, uri);
    }

    /** Opens a truncating output stream, trying "wt" then falling back to "w". */
    static OutputStream openOutput(ContentResolver resolver, Uri uri) throws IOException {
        try {
            OutputStream out = resolver.openOutputStream(uri, "wt");
            if (out != null) {
                return out;
            }
        } catch (FileNotFoundException | IllegalArgumentException | UnsupportedOperationException ignored) {
            // Fall back to the default mode below.
        }
        OutputStream out = resolver.openOutputStream(uri, "w");
        if (out == null) {
            throw new IOException("Cannot open the destination document for writing");
        }
        return out;
    }

    private static final class SafSink implements ChunkSink {
        private final Context app;
        private final Uri uri;
        private final OutputStream out;
        private boolean finished;
        private boolean aborted;

        SafSink(Context context, Uri uri) throws IOException {
            this.app = context.getApplicationContext();
            this.uri = uri;
            this.out = openOutput(this.app.getContentResolver(), uri);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            if (finished || aborted) {
                throw new IOException("Destination is closed");
            }
            out.write(buffer, offset, length);
        }

        @Override
        public void finish() throws IOException {
            if (finished) {
                return;
            }
            if (aborted) {
                throw new IOException("Destination was aborted");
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
                // Best-effort cleanup below.
            }
            ContentResolver resolver = app.getContentResolver();
            boolean deleted = false;
            try {
                deleted = DocumentsContract.deleteDocument(resolver, uri);
            } catch (Exception ignored) {
                deleted = false;
            }
            if (!deleted) {
                // Some providers do not support document deletion; truncate to zero bytes.
                try (OutputStream truncate = openOutput(resolver, uri)) {
                    truncate.flush();
                } catch (Exception ignored) {
                    // Nothing else can be done for an unsupported provider.
                }
            }
        }
    }
}
