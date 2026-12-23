package com.codyedwin.hubvault.core.github;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Git commit object as returned by the GitHub Git Data API. */
public final class GitCommit {
    private final String sha;
    private final String treeSha;
    private final List<String> parentShas;
    private final String message;

    public GitCommit(String sha, String treeSha, List<String> parentShas, String message) {
        this.sha = sha;
        this.treeSha = treeSha;
        this.parentShas = Collections.unmodifiableList(new ArrayList<>(parentShas));
        this.message = message == null ? "" : message;
    }

    public String sha() {
        return sha;
    }

    public String treeSha() {
        return treeSha;
    }

    public List<String> parentShas() {
        return parentShas;
    }

    public String message() {
        return message;
    }
}
