package com.codyedwin.hubvault.core.github;

import java.util.List;

/**
 * Minimal GitHub API surface needed by HubVault: repository metadata plus the
 * Git Data API (blobs, trees, commits, refs). Implementations must be
 * thread-safe for concurrent {@link #createBlob} calls.
 */
public interface GitHubClient {
    /** {@code GET /repos/{owner}/{repo}} with push-permission metadata. */
    RepoInfo getRepo(String owner, String repo);

    /** {@code POST /user/repos} creating a private repository for the token owner. */
    RepoInfo createPrivateRepo(String name, String description);

    /**
     * Returns the commit SHA of {@code refs/heads/<branch>}, or null when the
     * repository is empty or the branch does not exist yet.
     */
    String getRef(String owner, String repo, String branch);

    GitCommit getCommit(String owner, String repo, String commitSha);

    GitTree getTree(String owner, String repo, String treeSha, boolean recursive);

    /** Creates a blob from raw bytes (the client handles base64 encoding). */
    String createBlob(String owner, String repo, byte[] content);

    /** Fetches and decodes a blob's raw bytes. */
    byte[] getBlob(String owner, String repo, String blobSha);

    /**
     * Creates a tree relative to {@code baseTreeSha} (may be null for a root
     * tree when bootstrapping an empty repository).
     */
    String createTree(String owner, String repo, String baseTreeSha, List<TreeUpdate> updates);

    /** Creates a commit; {@code parentShas} may be empty for the first commit. */
    String createCommit(String owner, String repo, String message, String treeSha,
                        List<String> parentShas);

    /** Fast-forward updates {@code refs/heads/<branch>} to {@code newSha}. */
    String updateRef(String owner, String repo, String branch, String newSha);

    /** Creates {@code refs/heads/<branch>} pointing at {@code sha}. */
    String createRef(String owner, String repo, String branch, String sha);

    /**
     * Creates or replaces a file through the Contents API and returns the
     * resulting commit SHA. HubVault uses this only to bootstrap an empty
     * repository (Git Data API writes answer 409 "Git Repository is empty"
     * until the first commit exists).
     */
    String createFile(String owner, String repo, String branch, String path, byte[] content,
                      String message);
}
