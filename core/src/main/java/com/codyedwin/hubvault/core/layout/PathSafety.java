package com.codyedwin.hubvault.core.layout;

import java.util.List;

/** Path-safety helpers used when classifying repository tree entries. */
public final class PathSafety {
    private PathSafety() {}

    /** Returns true when {@code path} is a syntactically safe repo-relative path. */
    public static boolean isSafeRepoPath(String path) {
        try {
            RepoLayout.validateRepoPath(path);
            return true;
        } catch (LayoutException e) {
            return false;
        }
    }

    /**
     * Classifies a repository tree path within the HubVault file namespace.
     * Anything outside {@code <prefix>/files/<uuid>/(manifest.json|chunks/NNNNNN.bin)}
     * returns {@link Kind#UNRELATED}; malformed paths inside the namespace return
     * {@link Kind#INVALID} and must not be trusted.
     */
    public static Classification classify(RepoLayout layout, String path) {
        if (!isSafeRepoPath(path)) {
            return new Classification(Kind.INVALID, null, -1);
        }
        String foldersNamespace = layout.foldersDir() + "/";
        if (path.startsWith(foldersNamespace)) {
            String rest = path.substring(foldersNamespace.length());
            if (rest.length() == 41 && rest.endsWith(".json")
                    && rest.indexOf('/') < 0) {
                try {
                    FileId folderId = FileId.parse(rest.substring(0, 36));
                    if (layout.folderMarkerPath(folderId).equals(path)) {
                        return new Classification(Kind.FOLDER, folderId, -1);
                    }
                } catch (LayoutException ignored) {
                    return new Classification(Kind.INVALID, null, -1);
                }
            }
            return new Classification(Kind.INVALID, null, -1);
        }
        String namespace = layout.filesDir() + "/";
        if (!path.startsWith(namespace)) {
            return new Classification(Kind.UNRELATED, null, -1);
        }
        String rest = path.substring(namespace.length());
        String[] parts = rest.split("/", -1);
        if (parts.length < 2) {
            return new Classification(Kind.INVALID, null, -1);
        }
        FileId id;
        try {
            id = FileId.parse(parts[0]);
        } catch (LayoutException e) {
            return new Classification(Kind.INVALID, null, -1);
        }
        if (parts.length == 2 && "manifest.json".equals(parts[1])) {
            return new Classification(Kind.MANIFEST, id, -1);
        }
        if (parts.length == 3 && "chunks".equals(parts[1])) {
            try {
                int index = RepoLayout.parseChunkIndex(parts[2]);
                return new Classification(Kind.CHUNK, id, index);
            } catch (LayoutException e) {
                return new Classification(Kind.INVALID, id, -1);
            }
        }
        return new Classification(Kind.INVALID, id, -1);
    }

    /** Returns the valid file ids present in a tree, derived from owned manifest paths. */
    public static List<FileId> manifestFileIds(RepoLayout layout, Iterable<String> paths) {
        java.util.LinkedHashSet<FileId> ids = new java.util.LinkedHashSet<>();
        for (String path : paths) {
            Classification c = classify(layout, path);
            if (c.kind == Kind.MANIFEST && c.fileId != null) {
                ids.add(c.fileId);
            }
        }
        return new java.util.ArrayList<>(ids);
    }

    public enum Kind { MANIFEST, CHUNK, FOLDER, UNRELATED, INVALID }

    public static final class Classification {
        public final Kind kind;
        public final FileId fileId;
        public final int chunkIndex;

        Classification(Kind kind, FileId fileId, int chunkIndex) {
            this.kind = kind;
            this.fileId = fileId;
            this.chunkIndex = chunkIndex;
        }
    }
}
