package com.codyedwin.hubvault.saf;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Walks a SAF document tree (from {@code ACTION_OPEN_DOCUMENT_TREE}) without
 * the documentfile dependency. Preserves nested folder structure (including
 * empty folders), Unicode names and handles unknown sizes with AssetFileDescriptor
 * length or a streaming byte count fallback.
 */
public final class FolderTree {
    private static final int MAX_DEPTH = 32;

    public static final class FileEntry {
        public final Uri uri;
        public final String name;
        public final String mime;
        public final long size;

        FileEntry(Uri uri, String name, String mime, long size) {
            this.uri = uri;
            this.name = name;
            this.mime = mime;
            this.size = size;
        }
    }

    public static final class Node {
        public final String name;
        public final List<Node> folders = new ArrayList<>();
        public final List<FileEntry> files = new ArrayList<>();

        Node(String name) {
            this.name = name;
        }
    }

    public static final class ScanResult {
        public final Node root;
        public final int folderCount;
        public final int fileCount;
        public final List<String> warnings;

        ScanResult(Node root, int folderCount, int fileCount, List<String> warnings) {
            this.root = root;
            this.folderCount = folderCount;
            this.fileCount = fileCount;
            this.warnings = warnings;
        }
    }

    private FolderTree() {}

    public static ScanResult scan(Context context, Uri treeUri) throws IOException {
        if (treeUri == null) {
            throw new IOException("No folder was selected");
        }
        ContentResolver resolver = context.getContentResolver();
        String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
        if (rootDocId == null) {
            throw new IOException("Cannot read the selected folder");
        }
        Uri rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId);
        String rootName = querySingleName(resolver, rootDocUri);
        String safeRoot = sanitizeFolderName(rootName, "Folder");
        List<String> warnings = new ArrayList<>();
        int[] counts = new int[2];
        Set<String> visited = new HashSet<>();
        Node root = new Node(safeRoot);
        readChildren(context, treeUri, rootDocId, root, 0, visited, counts, warnings);
        // Count root itself as a folder created in the vault.
        counts[0]++;
        return new ScanResult(root, counts[0], counts[1], warnings);
    }

    private static void readChildren(Context context, Uri treeUri, String parentDocId,
                                     Node parent, int depth, Set<String> visited,
                                     int[] counts, List<String> warnings) {
        if (depth > MAX_DEPTH) {
            warnings.add("Skipped entries deeper than " + MAX_DEPTH + " levels under "
                    + parent.name);
            return;
        }
        if (!visited.add(parentDocId)) {
            warnings.add("Skipped a folder loop at " + parent.name);
            return;
        }
        ContentResolver resolver = context.getContentResolver();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri,
                parentDocId);
        List<String[]> rows = new ArrayList<>();
        try (Cursor c = resolver.query(childrenUri, new String[] {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String id = c.getString(0);
                    String name = c.getColumnCount() > 1 ? c.getString(1) : null;
                    String mime = c.getColumnCount() > 2 ? c.getString(2) : null;
                    String size = null;
                    if (c.getColumnCount() > 3 && !c.isNull(3)) {
                        size = String.valueOf(c.getLong(3));
                    }
                    if (id != null) {
                        rows.add(new String[] {id, name, mime, size});
                    }
                }
            }
        } catch (RuntimeException e) {
            warnings.add("Could not list " + parent.name + ": " + e.getMessage());
            return;
        }
        for (String[] row : rows) {
            String childId = row[0];
            String displayName = row[1] == null || row[1].trim().isEmpty() ? "Unnamed" : row[1];
            String mime = row[2] == null ? "" : row[2];
            Uri childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                Node child = new Node(sanitizeFolderName(displayName, "Folder"));
                parent.folders.add(child);
                counts[0]++;
                readChildren(context, treeUri, childId, child, depth + 1, visited, counts,
                        warnings);
            } else {
                String safeName = sanitizeFileName(displayName);
                if (mime.isEmpty()) {
                    String detected = resolver.getType(childUri);
                    mime = detected == null || detected.isEmpty()
                            ? "application/octet-stream" : detected;
                }
                long size = -1;
                if (row[3] != null) {
                    try {
                        size = Long.parseLong(row[3]);
                    } catch (NumberFormatException ignored) {
                        size = -1;
                    }
                }
                if (size < 0) {
                    size = lengthFromDescriptor(resolver, childUri);
                }
                if (size < 0) {
                    try {
                        size = countStream(resolver, childUri);
                    } catch (Exception e) {
                        warnings.add("Skipped " + safeName + ": cannot determine size");
                        continue;
                    }
                }
                parent.files.add(new FileEntry(childUri, safeName, mime, Math.max(0, size)));
                counts[1]++;
            }
        }
    }

    private static String querySingleName(ContentResolver resolver, Uri uri) {
        try (Cursor c = resolver.query(uri,
                new String[] {DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null,
                null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.trim().isEmpty()) {
                    return name;
                }
            }
        } catch (RuntimeException ignored) {
            // Fall through to default.
        }
        return null;
    }

    private static long lengthFromDescriptor(ContentResolver resolver, Uri uri) {
        try (AssetFileDescriptor afd = resolver.openAssetFileDescriptor(uri, "r")) {
            if (afd != null && afd.getLength() >= 0) {
                return afd.getLength();
            }
        } catch (Exception ignored) {
            // Fall through to stream counting.
        }
        return -1;
    }

    private static long countStream(ContentResolver resolver, Uri uri) throws IOException {
        InputStream in = resolver.openInputStream(uri);
        if (in == null) {
            throw new IOException("Cannot open stream");
        }
        long total = 0;
        byte[] buf = new byte[32 * 1024];
        try (InputStream stream = in) {
            int n;
            while ((n = stream.read(buf)) != -1) {
                total += Math.max(0, n);
            }
        }
        return total;
    }

    /** Folder display name: trimmed, no path separators/control characters, max 120 chars. */
    public static String sanitizeFolderName(String raw, String fallback) {
        String name = raw == null ? "" : raw.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 120; i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\') {
                sb.append('-');
            } else if (c >= 0x20 && c != 0x7f) {
                sb.append(c);
            }
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? fallback : out;
    }

    /** File display name: strips control characters and path separators, max 500 chars. */
    public static String sanitizeFileName(String raw) {
        String name = raw == null ? "" : raw;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 500; i++) {
            char c = name.charAt(i);
            if (c == '/') {
                sb.append('_');
            } else if (c >= 0x20 && c != 0x7f) {
                sb.append(c);
            }
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? "file" : out;
    }
}
