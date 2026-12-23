package com.codyedwin.hubvault.core.github;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A Git tree (optionally recursive) returned by the GitHub Git Data API. */
public final class GitTree {
    private final String sha;
    private final List<GitTreeEntry> entries;
    private final boolean truncated;

    public GitTree(String sha, List<GitTreeEntry> entries, boolean truncated) {
        this.sha = sha;
        this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
        this.truncated = truncated;
    }

    public String sha() {
        return sha;
    }

    public List<GitTreeEntry> entries() {
        return entries;
    }

    /** True when GitHub truncated the recursive listing; never treat as complete. */
    public boolean isTruncated() {
        return truncated;
    }
}
