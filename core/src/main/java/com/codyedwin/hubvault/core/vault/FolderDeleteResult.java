package com.codyedwin.hubvault.core.vault;

/** Result of an atomic folder deletion commit. */
public final class FolderDeleteResult {
    private final int removedEntries;
    private final int removedFolders;
    private final int removedItems;
    private final String commitSha;

    public FolderDeleteResult(int removedEntries, int removedFolders, int removedItems,
                              String commitSha) {
        this.removedEntries = removedEntries;
        this.removedFolders = removedFolders;
        this.removedItems = removedItems;
        this.commitSha = commitSha;
    }

    public int removedEntries() {
        return removedEntries;
    }

    public int removedFolders() {
        return removedFolders;
    }

    public int removedItems() {
        return removedItems;
    }

    public String commitSha() {
        return commitSha;
    }
}
