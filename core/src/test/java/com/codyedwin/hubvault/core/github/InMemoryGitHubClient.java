package com.codyedwin.hubvault.core.github;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory GitHub fake with real Git-like object semantics: content-addressed
 * blobs (exact git blob SHA-1), immutable trees/commits, fast-forward ref
 * updates and unshared blob storage that stays readable until deleted. Used by
 * vault tests to exercise uploads, resume, conflicts, listing, verify and
 * delete without network access.
 */
public final class InMemoryGitHubClient implements GitHubClient {
    private final Map<String, RepoInfo> repos = new LinkedHashMap<>();
    private final Map<String, byte[]> blobs = new HashMap<>();
    private final Map<String, TreeObject> trees = new HashMap<>();
    private final Map<String, CommitObject> commits = new HashMap<>();
    /** branch key "owner/repo#branch" -> commit sha */
    private final Map<String, String> refs = new HashMap<>();
    /** branch key -> commit history (oldest first) */
    private final Map<String, List<String>> history = new HashMap<>();

    // Instrumentation for tests.
    public final AtomicInteger createBlobCalls = new AtomicInteger();
    public final AtomicInteger getBlobCalls = new AtomicInteger();
    public final AtomicInteger createTreeCalls = new AtomicInteger();
    public final AtomicInteger createCommitCalls = new AtomicInteger();
    public final AtomicInteger updateRefCalls = new AtomicInteger();
    public final AtomicInteger createRefCalls = new AtomicInteger();
    public final AtomicInteger createFileCalls = new AtomicInteger();
    public final AtomicInteger getCommitCalls = new AtomicInteger();
    public final AtomicInteger getTreeCalls = new AtomicInteger();
    public volatile int failBlobOnCall = -1; // 1-based call number
    public volatile int failBlobTimes = 0;
    public volatile long blobDelayMs = 0;
    public volatile boolean conflictOnceOnUpdateRef = false;
    public volatile boolean conflictOnceOnCreateRef = false;
    public volatile boolean failUpdateRefWithServerOnce = false;
    public volatile List<String> lastTreeUpdatePaths = Collections.emptyList();
    public volatile int maxConcurrentBlobCalls = 0;
    private final AtomicInteger inFlightBlobs = new AtomicInteger();
    private final AtomicInteger blobCallNo = new AtomicInteger();
    private volatile boolean deletedBlob; // set when a delete test removes blobs

    public static final String EMPTY_TREE_SHA = com.codyedwin.hubvault.core.vault.VaultService.EMPTY_TREE_SHA;

    public static String gitBlobSha(byte[] content) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(("blob " + content.length + "\0").getBytes(StandardCharsets.UTF_8));
            md.update(content);
            return hex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha1(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            return hex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static String key(String owner, String repo) {
        return owner + "/" + repo;
    }

    private static String branchKey(String owner, String repo, String branch) {
        return owner + "/" + repo + "#" + branch;
    }

    /** Registers a repository; {@code push} controls push permission. */
    public synchronized void addRepo(String owner, String repo, boolean push) {
        repos.put(key(owner, repo),
                new RepoInfo(owner, repo, "main", true, push, push, false));
    }

    public synchronized void addRepo(RepoInfo info) {
        repos.put(key(info.owner(), info.name()), info);
    }

    @Override
    public synchronized RepoInfo getRepo(String owner, String repo) {
        RepoInfo info = repos.get(key(owner, repo));
        if (info == null) {
            throw new GitHubException.NotFound("Repository not found: " + owner + "/" + repo);
        }
        return info;
    }

    @Override
    public synchronized RepoInfo createPrivateRepo(String name, String description) {
        String owner = "CodyEdwin";
        String id = owner + "/" + name;
        if (repos.containsKey(id)) {
            throw new GitHubException.Conflict("Repository already exists", 422);
        }
        RepoInfo info = new RepoInfo(owner, name, "main", true, true, true, false);
        repos.put(id, info);
        return info;
    }

    @Override
    public synchronized String getRef(String owner, String repo, String branch) {
        requireRepo(owner, repo);
        return refs.get(branchKey(owner, repo, branch));
    }

    @Override
    public synchronized GitCommit getCommit(String owner, String repo, String commitSha) {
        requireRepo(owner, repo);
        getCommitCalls.incrementAndGet();
        CommitObject c = commits.get(commitSha);
        if (c == null) {
            throw new GitHubException.NotFound("Commit not found: " + commitSha);
        }
        return new GitCommit(c.sha, c.treeSha, c.parents, c.message);
    }

    @Override
    public synchronized GitTree getTree(String owner, String repo, String treeSha,
                                        boolean recursive) {
        requireRepo(owner, repo);
        getTreeCalls.incrementAndGet();
        if (EMPTY_TREE_SHA.equals(treeSha)) {
            // Like GitHub, the canonical empty tree is not addressable via getTree; the
            // vault service handles it without calling this method.
            throw new GitHubException.NotFound("Tree not found: " + treeSha);
        }
        TreeObject t = trees.get(treeSha);
        if (t == null) {
            throw new GitHubException.NotFound("Tree not found: " + treeSha);
        }
        List<GitTreeEntry> entries = new ArrayList<>();
        for (Map.Entry<String, String> e : t.entries.entrySet()) {
            if (recursive || e.getKey().indexOf('/') < 0) {
                entries.add(new GitTreeEntry(e.getKey(), "100644", "blob", e.getValue(),
                        blobs.get(e.getValue()) == null ? -1 : blobs.get(e.getValue()).length));
            }
        }
        return new GitTree(treeSha, entries, false);
    }

    @Override
    public String createBlob(String owner, String repo, byte[] content) {
        requireRepo(owner, repo);
        int callNo = createBlobCalls.incrementAndGet();
        int now = inFlightBlobs.incrementAndGet();
        synchronized (this) {
            if (now > maxConcurrentBlobCalls) {
                maxConcurrentBlobCalls = now;
            }
        }
        try {
            int failing;
            synchronized (this) {
                failing = (failBlobTimes > 0 && callNo == failBlobOnCall) ? 1 : 0;
                if (failing == 1) {
                    // One-shot failure simulates a mid-upload interruption.
                    failBlobTimes = 0;
                    failBlobOnCall = -1;
                }
            }
            long delay = blobDelayMs;
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new GitHubException.Cancelled("interrupted");
                }
            }
            if (failing == 1) {
                throw new GitHubException.Server("simulated blob upload failure", 502, null);
            }
            String sha = gitBlobSha(content);
            synchronized (this) {
                blobs.put(sha, content.clone());
            }
            return sha;
        } finally {
            inFlightBlobs.decrementAndGet();
        }
    }

    @Override
    public synchronized byte[] getBlob(String owner, String repo, String blobSha) {
        requireRepo(owner, repo);
        getBlobCalls.incrementAndGet();
        byte[] data = blobs.get(blobSha);
        if (data == null) {
            throw new GitHubException.NotFound("Blob not found: " + blobSha);
        }
        return data.clone();
    }

    @Override
    public synchronized String createTree(String owner, String repo, String baseTreeSha,
                                          List<TreeUpdate> updates) {
        requireRepo(owner, repo);
        createTreeCalls.incrementAndGet();
        List<String> updatePaths = new ArrayList<>(updates.size());
        for (TreeUpdate u : updates) {
            updatePaths.add(u.path());
        }
        lastTreeUpdatePaths = Collections.unmodifiableList(updatePaths);
        Map<String, String> map = new TreeMap<>();
        if (baseTreeSha != null) {
            TreeObject base = trees.get(baseTreeSha);
            if (base == null) {
                throw new GitHubException.Conflict("base tree not found", 422);
            }
            map.putAll(base.entries);
        }
        for (TreeUpdate u : updates) {
            if (u.isDelete()) {
                map.remove(u.path());
                String prefix = u.path() + "/";
                map.keySet().removeIf(p -> p.startsWith(prefix));
            } else {
                if (!blobs.containsKey(u.sha())) {
                    throw new GitHubException.Conflict("blob not found: " + u.sha(), 422);
                }
                map.put(u.path(), u.sha());
            }
        }
        StringBuilder canonical = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            canonical.append(e.getKey()).append('\0').append(e.getValue()).append('\n');
        }
        if (map.isEmpty()) {
            // Mirrors GitHub: create-tree returns 404 when the result would be empty.
            throw new GitHubException.NotFound("Repository or object not found (empty tree)");
        }
        String sha = sha1("tree\n" + canonical);
        trees.put(sha, new TreeObject(sha, new TreeMap<>(map)));
        return sha;
    }

    @Override
    public synchronized String createCommit(String owner, String repo, String message,
                                            String treeSha, List<String> parentShas) {
        requireRepo(owner, repo);
        createCommitCalls.incrementAndGet();
        if (!trees.containsKey(treeSha)) {
            throw new GitHubException.Conflict("tree not found", 422);
        }
        List<String> parents = new ArrayList<>(parentShas == null
                ? Collections.<String>emptyList() : parentShas);
        for (String p : parents) {
            if (!commits.containsKey(p)) {
                throw new GitHubException.Conflict("parent not found: " + p, 422);
            }
        }
        String sha = sha1("commit\n" + treeSha + "\n" + parents + "\n" + message + "\n"
                + commits.size());
        commits.put(sha, new CommitObject(sha, treeSha, parents, message));
        return sha;
    }

    @Override
    public synchronized String updateRef(String owner, String repo, String branch,
                                         String newSha) {
        requireRepo(owner, repo);
        updateRefCalls.incrementAndGet();
        if (failUpdateRefWithServerOnce) {
            failUpdateRefWithServerOnce = false;
            throw new GitHubException.Server("simulated publish outage", 503, null);
        }
        if (conflictOnceOnUpdateRef) {
            conflictOnceOnUpdateRef = false;
            // A concurrent writer advanced the branch after we computed our tree.
            createConcurrentCommit(owner, repo, branch);
        }
        String bk = branchKey(owner, repo, branch);
        String head = refs.get(bk);
        CommitObject commit = commits.get(newSha);
        if (commit == null) {
            throw new GitHubException.Conflict("commit not found", 422);
        }
        if (head == null) {
            throw new GitHubException.Conflict("branch does not exist", 422);
        }
        if (!commit.parents.contains(head)) {
            throw new GitHubException.Conflict("Update is not a fast forward", 422);
        }
        if (head.equals(newSha)) {
            throw new GitHubException.Conflict("Update is not a fast forward", 422);
        }
        refs.put(bk, newSha);
        history.computeIfAbsent(bk, k -> new ArrayList<>()).add(newSha);
        return newSha;
    }

    @Override
    public synchronized String createRef(String owner, String repo, String branch, String sha) {
        requireRepo(owner, repo);
        createRefCalls.incrementAndGet();
        if (conflictOnceOnCreateRef) {
            conflictOnceOnCreateRef = false;
            createConcurrentCommit(owner, repo, branch);
        }
        String bk = branchKey(owner, repo, branch);
        if (refs.containsKey(bk)) {
            throw new GitHubException.Conflict("Reference already exists", 422);
        }
        CommitObject commit = commits.get(sha);
        if (commit == null) {
            throw new GitHubException.Conflict("commit not found", 422);
        }
        refs.put(bk, sha);
        history.computeIfAbsent(bk, k -> new ArrayList<>()).add(sha);
        return sha;
    }

    @Override
    public synchronized String createFile(String owner, String repo, String branch, String path,
                                          byte[] content, String message) {
        requireRepo(owner, repo);
        createFileCalls.incrementAndGet();
        String bk = branchKey(owner, repo, branch);
        String head = refs.get(bk);
        String baseTree = head == null ? null : commits.get(head).treeSha;
        if (EMPTY_TREE_SHA.equals(baseTree)) {
            baseTree = null;
        }
        byte[] copy = content.clone();
        String blobSha = gitBlobSha(copy);
        blobs.put(blobSha, copy);
        Map<String, String> map = new TreeMap<>();
        if (baseTree != null) {
            map.putAll(trees.get(baseTree).entries);
        }
        map.put(path, blobSha);
        StringBuilder canonical = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            canonical.append(e.getKey()).append('\0').append(e.getValue()).append('\n');
        }
        String treeSha = sha1("tree\n" + canonical);
        trees.put(treeSha, new TreeObject(treeSha, map));
        List<String> parents = head == null ? Collections.<String>emptyList()
                : Collections.singletonList(head);
        String commitSha = sha1("commit\n" + treeSha + "\n" + parents + "\n" + message + "\n"
                + commits.size());
        commits.put(commitSha, new CommitObject(commitSha, treeSha, parents, message));
        refs.put(bk, commitSha);
        history.computeIfAbsent(bk, k -> new ArrayList<>()).add(commitSha);
        return commitSha;
    }

    /** Simulates another writer committing an unrelated file to the branch. */
    public synchronized String createConcurrentCommit(String owner, String repo, String branch) {
        String bk = branchKey(owner, repo, branch);
        String head = refs.get(bk);
        String baseTree = head == null ? null : commits.get(head).treeSha;
        if (EMPTY_TREE_SHA.equals(baseTree)) {
            baseTree = null;
        }
        byte[] content = ("concurrent-writer-" + System.nanoTime()).getBytes(StandardCharsets.UTF_8);
        String blobSha = gitBlobSha(content);
        blobs.put(blobSha, content);
        String treeSha = createTree(owner, repo, baseTree, Collections.singletonList(
                TreeUpdate.put("concurrent/" + branch.replace('/', '_') + "-" + System.nanoTime() + ".txt",
                        blobSha)));
        String commitSha = createCommit(owner, repo, "concurrent commit", treeSha,
                head == null ? Collections.<String>emptyList() : Collections.singletonList(head));
        if (head == null) {
            refs.put(bk, commitSha);
            history.computeIfAbsent(bk, k -> new ArrayList<>()).add(commitSha);
        } else {
            refs.put(bk, commitSha);
            history.computeIfAbsent(bk, k -> new ArrayList<>()).add(commitSha);
        }
        return commitSha;
    }

    /** Commits the canonical empty tree on the branch (as GitHub leaves after deleting everything). */
    public synchronized String commitEmptyTree(String owner, String repo, String branch,
                                               String message) {
        requireRepo(owner, repo);
        String bk = branchKey(owner, repo, branch);
        String head = refs.get(bk);
        List<String> parents = head == null ? Collections.<String>emptyList()
                : Collections.singletonList(head);
        String sha = sha1("commit\n" + EMPTY_TREE_SHA + "\n" + parents + "\n" + message + "\n"
                + commits.size());
        commits.put(sha, new CommitObject(sha, EMPTY_TREE_SHA, parents, message));
        refs.put(bk, sha);
        history.computeIfAbsent(bk, k -> new ArrayList<>()).add(sha);
        return sha;
    }

    /** Directly commits a file to the branch, bypassing HubVault. */
    public synchronized String seedFile(String owner, String repo, String branch,
                                        String path, byte[] content, String message) {
        String bk = branchKey(owner, repo, branch);
        String head = refs.get(bk);
        String baseTree = head == null ? null : commits.get(head).treeSha;
        if (EMPTY_TREE_SHA.equals(baseTree)) {
            baseTree = null;
        }
        String blobSha = gitBlobSha(content);
        blobs.put(blobSha, content.clone());
        String treeSha = createTree(owner, repo, baseTree, Collections.singletonList(
                TreeUpdate.put(path, blobSha)));
        String commitSha = createCommit(owner, repo, message, treeSha,
                head == null ? Collections.<String>emptyList() : Collections.singletonList(head));
        if (head == null) {
            createRef(owner, repo, branch, commitSha);
        } else {
            refs.put(bk, commitSha);
            history.computeIfAbsent(bk, k -> new ArrayList<>()).add(commitSha);
        }
        return commitSha;
    }

    public synchronized List<String> commitHistory(String owner, String repo, String branch) {
        List<String> h = history.get(branchKey(owner, repo, branch));
        return h == null ? Collections.<String>emptyList() : new ArrayList<>(h);
    }

    public synchronized int totalCommits() {
        return commits.size();
    }

    public synchronized int totalBlobs() {
        return blobs.size();
    }

    public synchronized boolean hasBlob(String sha) {
        return blobs.containsKey(sha);
    }

    public synchronized Map<String, String> flattenedTree(String owner, String repo,
                                                          String branch) {
        String head = refs.get(branchKey(owner, repo, branch));
        TreeMap<String, String> out = new TreeMap<>();
        if (head == null) {
            return out;
        }
        String treeSha = commits.get(head).treeSha;
        TreeObject t = trees.get(treeSha);
        if (t != null) {
            out.putAll(t.entries);
        }
        return out;
    }

    public synchronized Map<String, String> refsSnapshot() {
        return new HashMap<>(refs);
    }

    /** Removes a blob (simulates GitHub GC of an unreferenced blob). */
    public synchronized void evictBlob(String sha) {
        blobs.remove(sha);
    }

    /** Deletes blobs that are not referenced by the current branch commit. */
    public synchronized void gcUnreferencedBlobs(String owner, String repo, String branch) {
        String head = refs.get(branchKey(owner, repo, branch));
        Set<String> live = new HashSet<>();
        if (head != null) {
            TreeObject t = trees.get(commits.get(head).treeSha);
            if (t != null) {
                live.addAll(t.entries.values());
            }
        }
        blobs.keySet().retainAll(live);
    }

    private void requireRepo(String owner, String repo) {
        if (!repos.containsKey(key(owner, repo))) {
            throw new GitHubException.NotFound("Repository not found: " + owner + "/" + repo);
        }
    }

    private static final class TreeObject {
        final String sha;
        final Map<String, String> entries;

        TreeObject(String sha, Map<String, String> entries) {
            this.sha = sha;
            this.entries = entries;
        }
    }

    private static final class CommitObject {
        final String sha;
        final String treeSha;
        final List<String> parents;
        final String message;

        CommitObject(String sha, String treeSha, List<String> parents, String message) {
            this.sha = sha;
            this.treeSha = treeSha;
            this.parents = parents;
            this.message = message;
        }
    }

    /** Exposes tree changes for assertions. */
    public synchronized boolean treeContainsPath(String owner, String repo, String branch,
                                                 String path) {
        return flattenedTree(owner, repo, branch).containsKey(path);
    }

    /** Returns a sorted snapshot of all paths in the branch tree. */
    public synchronized List<String> paths(String owner, String repo, String branch) {
        return new ArrayList<>(flattenedTree(owner, repo, branch).keySet());
    }

    /** Flips one byte of the stored blob at {@code path} (simulates storage corruption). */
    public synchronized void corruptBlobAt(String owner, String repo, String branch,
                                           String path, int offset) {
        String sha = flattenedTree(owner, repo, branch).get(path);
        if (sha == null) {
            throw new IllegalStateException("No blob at " + path);
        }
        byte[] b = blobs.get(sha);
        if (b == null || offset < 0 || offset >= b.length) {
            throw new IllegalStateException("No bytes to corrupt at " + path);
        }
        b[offset] ^= 0x01;
    }

    /** Truncates the stored blob at {@code path} (simulates missing tail data). */
    public synchronized void truncateBlobAt(String owner, String repo, String branch,
                                            String path, int newLength) {
        String sha = flattenedTree(owner, repo, branch).get(path);
        if (sha == null) {
            throw new IllegalStateException("No blob at " + path);
        }
        byte[] b = blobs.get(sha);
        if (b == null) {
            throw new IllegalStateException("Missing blob at " + path);
        }
        blobs.put(sha, Arrays.copyOf(b, newLength));
    }

    /** Deletes a blob referenced by path, leaving a dangling tree entry. */
    public synchronized void deleteBlobAt(String owner, String repo, String branch,
                                          String path) {
        String sha = flattenedTree(owner, repo, branch).get(path);
        if (sha == null) {
            throw new IllegalStateException("No blob at " + path);
        }
        blobs.remove(sha);
    }

    /** Reads a blob referenced by path, or null. */
    public synchronized byte[] readPath(String owner, String repo, String branch, String path) {
        String sha = flattenedTree(owner, repo, branch).get(path);
        if (sha == null) {
            return null;
        }
        byte[] b = blobs.get(sha);
        return b == null ? null : Arrays.copyOf(b, b.length);
    }
}
