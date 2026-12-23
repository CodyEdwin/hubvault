package com.codyedwin.hubvault.core.vault;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Complete vault listing: files, folders and any skipped/corrupt entries. */
public final class VaultContents {
    private final List<VaultItem> items;
    private final List<VaultFolder> folders;
    private final List<String> skipped;

    public VaultContents(List<VaultItem> items, List<VaultFolder> folders, List<String> skipped) {
        this.items = Collections.unmodifiableList(new ArrayList<>(items));
        this.folders = Collections.unmodifiableList(new ArrayList<>(folders));
        this.skipped = Collections.unmodifiableList(new ArrayList<>(skipped));
    }

    public List<VaultItem> items() {
        return items;
    }

    public List<VaultFolder> folders() {
        return folders;
    }

    public List<String> skipped() {
        return skipped;
    }
}
