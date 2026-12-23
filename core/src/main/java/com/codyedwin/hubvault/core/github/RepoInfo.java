package com.codyedwin.hubvault.core.github;

/** Repository metadata needed for validation and empty-repo handling. */
public final class RepoInfo {
    private final String owner;
    private final String name;
    private final String defaultBranch;
    private final boolean privateRepo;
    private final boolean canPush;
    private final boolean canAdmin;
    private final boolean archived;

    public RepoInfo(String owner, String name, String defaultBranch, boolean privateRepo,
                    boolean canPush, boolean canAdmin, boolean archived) {
        this.owner = owner;
        this.name = name;
        this.defaultBranch = defaultBranch;
        this.privateRepo = privateRepo;
        this.canPush = canPush;
        this.canAdmin = canAdmin;
        this.archived = archived;
    }

    public String owner() {
        return owner;
    }

    public String name() {
        return name;
    }

    public String fullName() {
        return owner + "/" + name;
    }

    public String defaultBranch() {
        return defaultBranch;
    }

    public boolean isPrivate() {
        return privateRepo;
    }

    /** True when the authenticated token can push to this repository. */
    public boolean canPush() {
        return canPush;
    }

    public boolean canAdmin() {
        return canAdmin;
    }

    public boolean isArchived() {
        return archived;
    }

    @Override
    public String toString() {
        return "RepoInfo{" + fullName() + " default=" + defaultBranch + " private=" + privateRepo
                + " push=" + canPush + " admin=" + canAdmin + " archived=" + archived + "}";
    }
}
