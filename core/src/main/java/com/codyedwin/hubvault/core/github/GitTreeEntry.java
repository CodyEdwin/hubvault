package com.codyedwin.hubvault.core.github;

/** One entry of a Git tree. */
public final class GitTreeEntry {
    private final String path;
    private final String mode;
    private final String type;
    private final String sha;
    private final long size;

    public GitTreeEntry(String path, String mode, String type, String sha, long size) {
        this.path = path;
        this.mode = mode;
        this.type = type;
        this.sha = sha;
        this.size = size;
    }

    public String path() {
        return path;
    }

    public String mode() {
        return mode;
    }

    public String type() {
        return type;
    }

    public String sha() {
        return sha;
    }

    /** Blob size in bytes, or -1 when GitHub did not report one. */
    public long size() {
        return size;
    }

    public boolean isBlob() {
        return "blob".equals(type);
    }

    @Override
    public String toString() {
        return "GitTreeEntry{" + type + " " + mode + " " + sha + " " + path + "}";
    }
}
