package com.codyedwin.hubvault.core.github;

import com.codyedwin.hubvault.core.layout.RepoLayout;

/** One entry for {@code POST /git/trees}: either an upsert of a blob or a deletion. */
public final class TreeUpdate {
    private final String path;
    private final String sha;

    private TreeUpdate(String path, String sha) {
        if (path == null) {
            throw new IllegalArgumentException("Tree path is required");
        }
        RepoLayout.validateRepoPath(path);
        this.path = path;
        this.sha = sha;
    }

    /** Adds or replaces a file with the given blob SHA (mode 100644). */
    public static TreeUpdate put(String path, String blobSha) {
        RepoLayout.validateBlobSha(blobSha);
        return new TreeUpdate(path, blobSha);
    }

    /** Deletes a path via a {@code sha: null} tree entry. */
    public static TreeUpdate delete(String path) {
        return new TreeUpdate(path, null);
    }

    public String path() {
        return path;
    }

    public String mode() {
        return "100644";
    }

    public String type() {
        return "blob";
    }

    /** Blob SHA, or null for deletion. */
    public String sha() {
        return sha;
    }

    public boolean isDelete() {
        return sha == null;
    }
}
