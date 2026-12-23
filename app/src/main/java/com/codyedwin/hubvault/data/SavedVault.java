package com.codyedwin.hubvault.data;

import com.codyedwin.hubvault.core.layout.VaultRef;

/** Persisted vault coordinates (no secret material). */
public final class SavedVault {
    public final long id;
    public final String label;
    public final String owner;
    public final String repo;
    public final String branch;
    public final String prefix;
    public final long createdAt;
    public final long updatedAt;

    public SavedVault(long id, String label, String owner, String repo, String branch,
                      String prefix, long createdAt, long updatedAt) {
        this.id = id;
        this.label = label;
        this.owner = owner;
        this.repo = repo;
        this.branch = branch;
        this.prefix = prefix;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public VaultRef toRef() {
        return VaultRef.of(label, owner, repo, branch, prefix);
    }

    public String fullName() {
        return owner + "/" + repo;
    }

    public String coordinates() {
        return owner + "/" + repo + " @ " + branch + " · " + prefix;
    }
}
