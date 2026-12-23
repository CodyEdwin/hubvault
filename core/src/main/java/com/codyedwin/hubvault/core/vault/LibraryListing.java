package com.codyedwin.hubvault.core.vault;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Result of listing a vault: valid items plus manifest paths that were skipped as invalid. */
public final class LibraryListing {
    private final List<VaultItem> items;
    private final List<String> skipped;

    public LibraryListing(List<VaultItem> items, List<String> skipped) {
        this.items = Collections.unmodifiableList(new ArrayList<>(items));
        this.skipped = Collections.unmodifiableList(new ArrayList<>(skipped));
    }

    public List<VaultItem> items() {
        return items;
    }

    /** Human-readable reasons for manifests that could not be trusted or decoded. */
    public List<String> skipped() {
        return skipped;
    }
}
