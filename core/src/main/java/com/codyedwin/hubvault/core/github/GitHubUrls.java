package com.codyedwin.hubvault.core.github;

import com.codyedwin.hubvault.core.layout.RepoLayout;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Locale;

/** Builds GitHub REST URLs; pure function, unit-tested without network. */
public final class GitHubUrls {
    public static final String DEFAULT_API_BASE = "https://api.github.com";

    private final String base;

    public GitHubUrls(String apiBase) {
        if (apiBase == null) {
            throw new IllegalArgumentException("API base URL is required");
        }
        String trimmed = apiBase.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        boolean https = lower.startsWith("https://");
        boolean loopbackHttp = lower.startsWith("http://127.0.0.1")
                || lower.startsWith("http://localhost")
                || lower.startsWith("http://[::1]");
        if (!https && !loopbackHttp) {
            throw new IllegalArgumentException(
                    "GitHub API base must use https (plain http is allowed only for loopback tests)");
        }
        this.base = trimmed;
    }

    public static GitHubUrls defaultApi() {
        return new GitHubUrls(DEFAULT_API_BASE);
    }

    public String base() {
        return base;
    }

    public String userRepos() {
        return base + "/user/repos";
    }

    public String repo(String owner, String repo) {
        return base + "/repos/" + seg(owner) + "/" + seg(repo);
    }

    /** Contents API URL for a repository-relative path (segments encoded, '/' kept). */
    public String contents(String owner, String repo, String path) {
        RepoLayout.validateRepoPath(path);
        StringBuilder sb = new StringBuilder(repo(owner, repo)).append("/contents/");
        String[] parts = path.split("/", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(seg(parts[i]));
        }
        return sb.toString();
    }

    /** GET a single reference: {@code /git/ref/heads/<branch>} (singular). */
    public String gitRef(String owner, String repo, String branch) {
        validateBranchForUrl(branch);
        return repo(owner, repo) + "/git/ref/heads/" + encodeBranch(branch);
    }

    /** PATCH a reference: {@code /git/refs/heads/<branch>} (plural, per GitHub docs). */
    public String gitRefUpdate(String owner, String repo, String branch) {
        validateBranchForUrl(branch);
        return repo(owner, repo) + "/git/refs/heads/" + encodeBranch(branch);
    }

    public String gitRefs(String owner, String repo) {
        return repo(owner, repo) + "/git/refs";
    }

    public String gitCommit(String owner, String repo, String sha) {
        return repo(owner, repo) + "/git/commits/" + seg(sha);
    }

    public String gitCommits(String owner, String repo) {
        return repo(owner, repo) + "/git/commits";
    }

    public String gitTree(String owner, String repo, String sha, boolean recursive) {
        return repo(owner, repo) + "/git/trees/" + seg(sha) + (recursive ? "?recursive=1" : "");
    }

    public String gitTrees(String owner, String repo) {
        return repo(owner, repo) + "/git/trees";
    }

    public String gitBlob(String owner, String repo, String sha) {
        return repo(owner, repo) + "/git/blobs/" + seg(sha);
    }

    public String gitBlobs(String owner, String repo) {
        return repo(owner, repo) + "/git/blobs";
    }

    /** Encodes a branch name for a URL path, keeping path separators as '/'. */
    public static String encodeBranch(String branch) {
        validateBranchForUrl(branch);
        String[] parts = branch.split("/", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(seg(parts[i]));
        }
        return sb.toString();
    }

    private static void validateBranchForUrl(String branch) {
        if (branch == null || branch.isEmpty()) {
            throw new IllegalArgumentException("Branch is required");
        }
        try {
            com.codyedwin.hubvault.core.layout.RepoLayout.validateBranch(branch);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    /** Percent-encodes one path segment using UTF-8 (space becomes %20). */
    public static String seg(String value) {
        if (value == null) {
            throw new IllegalArgumentException("Path segment is required");
        }
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("%7E", "~");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 unavailable", e);
        }
    }
}
