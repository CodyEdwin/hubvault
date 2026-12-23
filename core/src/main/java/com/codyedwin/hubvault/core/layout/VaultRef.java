package com.codyedwin.hubvault.core.layout;

import java.util.Objects;

/**
 * Validated, non-secret vault coordinates: a GitHub repository, branch and
 * storage prefix plus a user-facing label. Access tokens are deliberately not
 * part of this type so it is safe to persist and print.
 */
public final class VaultRef {
    private final String label;
    private final String owner;
    private final String repo;
    private final String branch;
    private final String prefix;
    private final RepoLayout layout;

    private VaultRef(String label, String owner, String repo, String branch, String prefix) {
        this.label = label;
        this.owner = owner;
        this.repo = repo;
        this.branch = branch;
        this.prefix = prefix;
        this.layout = RepoLayout.ofPrefix(prefix);
    }

    /**
     * Creates validated coordinates. {@code branch} defaults to {@code main}
     * and {@code prefix} defaults to {@code hubvault} when null/blank.
     */
    public static VaultRef of(String label, String owner, String repo, String branch, String prefix) {
        RepoLayout.validateOwner(owner);
        RepoLayout.validateRepo(repo);
        String b = branch == null || branch.trim().isEmpty()
                ? RepoLayout.DEFAULT_BRANCH : branch.trim();
        String p = prefix == null || prefix.trim().isEmpty()
                ? RepoLayout.DEFAULT_PREFIX : prefix.trim();
        RepoLayout.validateBranch(b);
        RepoLayout.validatePrefix(p);
        String l = label == null ? "" : label.trim();
        if (l.isEmpty()) {
            l = repo;
        }
        if (l.length() > 80) {
            throw new LayoutException("Vault label is too long (max 80 characters)");
        }
        return new VaultRef(l, owner, repo, b, p);
    }

    public String label() {
        return label;
    }

    public String owner() {
        return owner;
    }

    public String repo() {
        return repo;
    }

    public String fullName() {
        return owner + "/" + repo;
    }

    public String branch() {
        return branch;
    }

    public String prefix() {
        return prefix;
    }

    public RepoLayout layout() {
        return layout;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof VaultRef)) {
            return false;
        }
        VaultRef v = (VaultRef) other;
        return label.equals(v.label) && owner.equals(v.owner) && repo.equals(v.repo)
                && branch.equals(v.branch) && prefix.equals(v.prefix);
    }

    @Override
    public int hashCode() {
        return Objects.hash(label, owner, repo, branch, prefix);
    }

    @Override
    public String toString() {
        return "VaultRef{" + label + " " + fullName() + "@" + branch + ":" + prefix + "}";
    }
}
