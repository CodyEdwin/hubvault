package com.codyedwin.hubvault.core.vault;

/** Result of deleting a file's manifest and chunks in one atomic commit. */
public final class DeleteResult {
    private final int removedEntries;
    private final boolean manifestRemoved;
    private final String commitSha;

    public DeleteResult(int removedEntries, boolean manifestRemoved, String commitSha) {
        this.removedEntries = removedEntries;
        this.manifestRemoved = manifestRemoved;
        this.commitSha = commitSha;
    }

    public static DeleteResult empty() {
        return new DeleteResult(0, false, null);
    }

    public int removedEntries() {
        return removedEntries;
    }

    public boolean manifestRemoved() {
        return manifestRemoved;
    }

    /** Commit SHA of the delete commit, or null when nothing existed. */
    public String commitSha() {
        return commitSha;
    }

    public boolean nothingToDelete() {
        return removedEntries == 0;
    }
}
