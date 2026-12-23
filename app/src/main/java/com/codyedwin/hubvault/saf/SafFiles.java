package com.codyedwin.hubvault.saf;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

/** SAF metadata queries and persistable-permission helpers. */
public final class SafFiles {
    private SafFiles() {}

    public static final class DocumentMeta {
        public final String name;
        public final long size;
        public final String mime;

        public DocumentMeta(String name, long size, String mime) {
            this.name = name;
            this.size = size;
            this.mime = mime;
        }
    }

    /** Reads display name, size and MIME type from a SAF document URI. */
    public static DocumentMeta query(ContentResolver resolver, Uri uri) {
        String name = null;
        long size = -1;
        try (Cursor c = resolver.query(uri, new String[] {
                OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIdx = c.getColumnIndex(OpenableColumns.SIZE);
                if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                    name = c.getString(nameIdx);
                }
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                    size = c.getLong(sizeIdx);
                }
            }
        } catch (RuntimeException ignored) {
            // Fall through to defaults below.
        }
        if (name == null || name.trim().isEmpty()) {
            String last = uri.getLastPathSegment();
            name = last == null || last.isEmpty() ? "file" : last;
        }
        if (size < 0) {
            try (android.content.res.AssetFileDescriptor afd =
                         resolver.openAssetFileDescriptor(uri, "r")) {
                if (afd != null && afd.getLength() >= 0) {
                    size = afd.getLength();
                }
            } catch (Exception ignored) {
                // Size remains unknown; the caller decides how to report it.
            }
        }
        String mime = resolver.getType(uri);
        if (mime == null || mime.trim().isEmpty()) {
            mime = "application/octet-stream";
        }
        return new DocumentMeta(name, size, mime);
    }

    /** Persists a SAF read grant (best effort; the picker already grants it for this session). */
    public static void persistRead(ContentResolver resolver, Uri uri) {
        try {
            resolver.takePersistableUriPermission(uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Provider did not offer a persistable grant; the transient grant still works.
        }
    }

    /** Persists a SAF write grant for a created document (best effort). */
    public static void persistWrite(ContentResolver resolver, Uri uri) {
        try {
            resolver.takePersistableUriPermission(uri,
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Not persistable; transient grant is enough while the process lives.
        }
    }

    public static boolean exists(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri,
                new String[] {OpenableColumns.SIZE}, null, null, null)) {
            return c != null && c.getCount() > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
