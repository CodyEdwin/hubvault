package com.codyedwin.hubvault.core.layout;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Validates GitHub coordinates and derives repository paths.
 *
 * <p>All remote paths are derived from validated values in this class. Paths
 * or ids read from a downloaded manifest are never concatenated into a
 * repository path.</p>
 */
public final class RepoLayout {
    public static final int MAX_CHUNKS = 1_000_000;
    public static final String DEFAULT_BRANCH = "main";
    public static final String DEFAULT_PREFIX = "hubvault";

    private static final Pattern OWNER = Pattern.compile(
            "\\A[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?\\z");
    private static final Pattern REPO = Pattern.compile("\\A[A-Za-z0-9._-]{1,100}\\z");
    private static final Pattern PREFIX_SEGMENT = Pattern.compile("\\A[A-Za-z0-9._-]{1,64}\\z");
    private static final Pattern BLOB_SHA = Pattern.compile("\\A[0-9a-f]{40}\\z");

    private final String prefix;
    private final List<String> prefixSegments;

    private RepoLayout(String prefix, List<String> prefixSegments) {
        this.prefix = prefix;
        this.prefixSegments = prefixSegments;
    }

    /** Creates a layout rooted at a validated prefix (no leading/trailing slash). */
    public static RepoLayout ofPrefix(String prefix) {
        validatePrefix(prefix);
        List<String> segments = splitPrefix(prefix);
        return new RepoLayout(prefix, segments);
    }

    public static RepoLayout defaultLayout() {
        return ofPrefix(DEFAULT_PREFIX);
    }

    public String prefix() {
        return prefix;
    }

    /** {@code <prefix>/files/<fileId>/manifest.json} */
    public String manifestPath(FileId fileId) {
        requireFileId(fileId);
        return fileDir(fileId) + "/manifest.json";
    }

    /** {@code <prefix>/files/<fileId>} */
    public String fileDir(FileId fileId) {
        requireFileId(fileId);
        return prefix + "/files/" + fileId;
    }

    /** {@code <prefix>/files/<fileId>/chunks/000000.bin} etc. */
    public String chunkPath(FileId fileId, int index) {
        validateChunkIndex(index);
        return chunksDir(fileId) + "/" + chunkFileName(index);
    }

    /** {@code <prefix>/files/<fileId>/chunks} */
    public String chunksDir(FileId fileId) {
        requireFileId(fileId);
        return fileDir(fileId) + "/chunks";
    }

    /** {@code <prefix>/files} */
    public String filesDir() {
        return prefix + "/files";
    }

    /** {@code <prefix>/folders} */
    public String foldersDir() {
        return prefix + "/folders";
    }

    /** {@code <prefix>/folders/<folderId>.json} */
    public String folderMarkerPath(FileId folderId) {
        requireFileId(folderId);
        return foldersDir() + "/" + folderId + ".json";
    }

    public static String chunkFileName(int index) {
        validateChunkIndex(index);
        return String.format(java.util.Locale.ROOT, "%06d.bin", index);
    }

    public static void validateOwner(String owner) {
        if (owner == null || !OWNER.matcher(owner).matches()) {
            throw new LayoutException(
                    "Invalid repository owner: use 1-39 letters, digits or single hyphens");
        }
    }

    public static void validateRepo(String repo) {
        if (repo == null || !REPO.matcher(repo).matches()
                || ".".equals(repo) || "..".equals(repo)) {
            throw new LayoutException(
                    "Invalid repository name: use 1-100 letters, digits, '.', '_' or '-'");
        }
    }

    public static void validateBranch(String branch) {
        if (branch == null || branch.isEmpty() || branch.length() > 200) {
            throw new LayoutException("Invalid branch name");
        }
        if (branch.startsWith("/") || branch.endsWith("/") || branch.startsWith(".")
                || branch.endsWith(".") || branch.contains("..") || branch.contains("//")
                || branch.contains("@{") || branch.endsWith(".lock")) {
            throw new LayoutException("Invalid branch name: " + branch);
        }
        for (int i = 0; i < branch.length(); i++) {
            char c = branch.charAt(i);
            if (c <= 0x20 || c == 0x7f || "~^:?*[\\".indexOf(c) >= 0) {
                throw new LayoutException("Invalid branch name: unsupported character");
            }
        }
    }

    public static void validatePrefix(String prefix) {
        if (prefix == null || prefix.isEmpty() || prefix.length() > 200) {
            throw new LayoutException("Invalid storage prefix");
        }
        splitPrefix(prefix);
    }

    public static void validateChunkIndex(int index) {
        if (index < 0 || index >= MAX_CHUNKS) {
            throw new LayoutException("Chunk index out of range: " + index);
        }
    }

    public static void validateBlobSha(String blobSha) {
        if (blobSha == null || !BLOB_SHA.matcher(blobSha).matches()) {
            throw new LayoutException("Invalid Git blob SHA");
        }
    }

    /**
     * Validates a repository-relative path for safety: no leading/trailing
     * slash, no empty segments, no {@code .}/{@code ..}, no backslash, control
     * characters or whitespace.
     */
    public static List<String> validateRepoPath(String path) {
        if (path == null || path.isEmpty() || path.length() > 1024) {
            throw new LayoutException("Invalid repository path");
        }
        if (path.startsWith("/") || path.endsWith("/") || path.indexOf('\\') >= 0) {
            throw new LayoutException("Unsafe repository path");
        }
        String[] parts = path.split("/", -1);
        List<String> segments = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw new LayoutException("Unsafe repository path segment");
            }
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (c <= 0x20 || c == 0x7f) {
                    throw new LayoutException("Unsafe repository path character");
                }
            }
            segments.add(part);
        }
        return segments;
    }

    /**
     * Asserts that {@code path} is a manifest or chunk path belonging to
     * {@code fileId} in this layout.
     */
    public void requireOwnedPath(FileId fileId, String path) {
        requireFileId(fileId);
        if (path == null) {
            throw new LayoutException("Missing repository path");
        }
        if (path.equals(manifestPath(fileId))) {
            return;
        }
        String chunks = chunksDir(fileId) + "/";
        if (path.startsWith(chunks)) {
            String tail = path.substring(chunks.length());
            if (tail.length() == 10 && tail.endsWith(".bin")) {
                int idx = parseChunkIndex(tail);
                if (chunkPath(fileId, idx).equals(path)) {
                    return;
                }
            }
        }
        throw new LayoutException("Repository path does not belong to file " + fileId);
    }

    /** Parses a canonical {@code 000000.bin} chunk filename. */
    public static int parseChunkIndex(String chunkFileName) {
        if (chunkFileName == null || chunkFileName.length() != 10
                || !chunkFileName.endsWith(".bin")) {
            throw new LayoutException("Invalid chunk file name");
        }
        String digits = chunkFileName.substring(0, 6);
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                throw new LayoutException("Invalid chunk file name");
            }
        }
        int index = Integer.parseInt(digits);
        validateChunkIndex(index);
        return index;
    }

    private static List<String> splitPrefix(String prefix) {
        if (prefix == null) {
            throw new LayoutException("Invalid storage prefix");
        }
        if (prefix.startsWith("/") || prefix.endsWith("/") || prefix.contains("//")
                || prefix.indexOf('\\') >= 0) {
            throw new LayoutException("Invalid storage prefix: use relative path segments");
        }
        String[] parts = prefix.split("/", -1);
        List<String> segments = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (!PREFIX_SEGMENT.matcher(part).matches()
                    || ".".equals(part) || "..".equals(part)) {
                throw new LayoutException("Invalid storage prefix segment");
            }
            segments.add(part);
        }
        if (segments.isEmpty()) {
            throw new LayoutException("Invalid storage prefix");
        }
        return segments;
    }

    private static void requireFileId(FileId fileId) {
        if (fileId == null) {
            throw new LayoutException("File id is required");
        }
    }
}
