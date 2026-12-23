package com.codyedwin.hubvault.core.github;

import com.codyedwin.hubvault.core.Version;
import com.codyedwin.hubvault.core.layout.RepoLayout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * GitHub REST client for HubVault, implemented with pure-Java OkHttp 3.14.9.
 *
 * <p>Security: bearer tokens are only placed in the Authorization header of
 * HTTPS requests; they are never logged, echoed in exceptions or included in
 * response bodies read back to callers. Transport failures are retried by
 * {@link RetryPolicy} which honours {@code Retry-After} and
 * {@code X-RateLimit-Reset}.</p>
 */
public final class GitHubRestClient implements GitHubClient, AutoCloseable {
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final int MAX_METADATA_BYTES = 4 * 1024 * 1024;
    private static final int MAX_BLOB_RESPONSE_BYTES = 12 * 1024 * 1024;
    private static final int MAX_ERROR_MESSAGE = 300;
    private static final int REF_VISIBILITY_POLLS = 6;
    private static final long REF_VISIBILITY_BASE_DELAY_MS = 100;

    private final GitHubUrls urls;
    private final String token;
    private final RetryPolicy retryPolicy;
    private final LongSupplier clockMs;
    private final OkHttpClient http;

    public GitHubRestClient(String token) {
        this(GitHubUrls.DEFAULT_API_BASE, token, RetryPolicy.defaults(), System::currentTimeMillis);
    }

    public GitHubRestClient(String apiBase, String token, RetryPolicy retryPolicy,
                            LongSupplier clockMs) {
        if (token == null || token.trim().isEmpty()) {
            throw new IllegalArgumentException("A GitHub access token is required");
        }
        if (retryPolicy == null) {
            throw new IllegalArgumentException("Retry policy is required");
        }
        this.urls = new GitHubUrls(apiBase);
        this.token = token.trim();
        this.retryPolicy = retryPolicy;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.http = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(45, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build();
    }

    @Override
    public RepoInfo getRepo(String owner, String repo) {
        requireOwnerRepo(owner, repo);
        ApiResponse r = execute("GET", urls.repo(owner, repo), null, "reading repository",
                MAX_METADATA_BYTES);
        return parseRepo(parseObject(r, "repository"));
    }

    @Override
    public RepoInfo createPrivateRepo(String name, String description) {
        RepoLayout.validateRepo(name);
        JSONObject body = new JSONObject();
        try {
            body.put("name", name);
            body.put("private", true);
            body.put("auto_init", false);
            body.put("description", description == null ? "" : description);
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Failed to build request", 0, e);
        }
        ApiResponse r = execute("POST", urls.userRepos(), body, "creating private repository",
                MAX_METADATA_BYTES);
        return parseRepo(parseObject(r, "repository"));
    }

    @Override
    public String getRef(String owner, String repo, String branch) {
        requireOwnerRepo(owner, repo);
        try {
            ApiResponse r = execute("GET", urls.gitRef(owner, repo, branch), null,
                    "reading branch ref", MAX_METADATA_BYTES);
            Object payload = new JSONTokener(r.body).nextValue();
            if (payload instanceof JSONObject) {
                return refObjectSha((JSONObject) payload, 0);
            }
            if (payload instanceof JSONArray) {
                JSONArray arr = (JSONArray) payload;
                String wanted = "refs/heads/" + branch;
                for (int i = 0; i < arr.length(); i++) {
                    Object raw = arr.opt(i);
                    if (raw instanceof JSONObject) {
                        JSONObject item = (JSONObject) raw;
                        if (wanted.equals(item.optString("ref"))) {
                            return refObjectSha(item, 0);
                        }
                    }
                }
                return null;
            }
            throw new GitHubException.InvalidResponse("Unexpected ref response", 200, null);
        } catch (GitHubException.NotFound e) {
            return null;
        } catch (GitHubException.Conflict e) {
            // GitHub answers 409 "Git Repository is empty." for a brand-new repo.
            return null;
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Malformed ref response", 200, e);
        }
    }

    @Override
    public GitCommit getCommit(String owner, String repo, String commitSha) {
        requireOwnerRepo(owner, repo);
        requireSha(commitSha, "commit");
        ApiResponse r = execute("GET", urls.gitCommit(owner, repo, commitSha), null,
                "reading commit", MAX_METADATA_BYTES);
        JSONObject obj = parseObject(r, "commit");
        try {
            String sha = requireSha(obj.optString("sha"), "commit");
            JSONObject tree = obj.optJSONObject("tree");
            if (tree == null) {
                throw new GitHubException.InvalidResponse("Commit has no tree", 200, null);
            }
            String treeSha = requireSha(tree.optString("sha"), "tree");
            JSONArray parentsArr = obj.optJSONArray("parents");
            List<String> parents = new ArrayList<>();
            if (parentsArr != null) {
                for (int i = 0; i < parentsArr.length(); i++) {
                    JSONObject p = parentsArr.optJSONObject(i);
                    if (p == null) {
                        throw new GitHubException.InvalidResponse("Malformed parent", 200, null);
                    }
                    parents.add(requireSha(p.optString("sha"), "parent"));
                }
            }
            return new GitCommit(sha, treeSha, parents, obj.optString("message", ""));
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Malformed commit response", 200, e);
        }
    }

    @Override
    public GitTree getTree(String owner, String repo, String treeSha, boolean recursive) {
        requireOwnerRepo(owner, repo);
        requireSha(treeSha, "tree");
        ApiResponse r = execute("GET", urls.gitTree(owner, repo, treeSha, recursive), null,
                "reading tree", MAX_METADATA_BYTES);
        JSONObject obj = parseObject(r, "tree");
        try {
            String sha = requireSha(obj.optString("sha", treeSha), "tree");
            JSONArray arr = obj.optJSONArray("tree");
            if (arr == null) {
                throw new GitHubException.InvalidResponse("Tree response has no entries", 200, null);
            }
            List<GitTreeEntry> entries = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.optJSONObject(i);
                if (e == null) {
                    continue;
                }
                String path = e.optString("path", "");
                String mode = e.optString("mode", "");
                String type = e.optString("type", "");
                String entrySha = e.optString("sha", "");
                long size = e.has("size") && !e.isNull("size") ? e.optLong("size", -1) : -1;
                if ("blob".equals(type) && !ChunkEntryShas.isSha1(entrySha)) {
                    throw new GitHubException.InvalidResponse("Tree blob has invalid sha", 200, null);
                }
                entries.add(new GitTreeEntry(path, mode, type, entrySha, size));
            }
            return new GitTree(sha, entries, obj.optBoolean("truncated", false));
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Malformed tree response", 200, e);
        }
    }

    @Override
    public String createBlob(String owner, String repo, byte[] content) {
        requireOwnerRepo(owner, repo);
        if (content == null) {
            throw new IllegalArgumentException("Blob content is required");
        }
        JSONObject body = new JSONObject();
        try {
            body.put("content", Base64.getEncoder().encodeToString(content));
            body.put("encoding", "base64");
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Failed to build request", 0, e);
        }
        ApiResponse r = execute("POST", urls.gitBlobs(owner, repo), body, "uploading blob",
                MAX_METADATA_BYTES);
        JSONObject obj = parseObject(r, "blob");
        return requireSha(obj.optString("sha"), "blob");
    }

    @Override
    public byte[] getBlob(String owner, String repo, String blobSha) {
        requireOwnerRepo(owner, repo);
        requireSha(blobSha, "blob");
        ApiResponse r = execute("GET", urls.gitBlob(owner, repo, blobSha), null,
                "downloading blob", MAX_BLOB_RESPONSE_BYTES);
        JSONObject obj = parseObject(r, "blob");
        String encoding = obj.optString("encoding", "base64");
        String content = obj.optString("content", null);
        if (content == null || !"base64".equals(encoding)) {
            throw new GitHubException.InvalidResponse("Blob response is not base64", 200, null);
        }
        try {
            return Base64.getMimeDecoder().decode(content);
        } catch (IllegalArgumentException e) {
            throw new GitHubException.InvalidResponse("Blob content is not valid base64", 200, e);
        }
    }

    @Override
    public String createTree(String owner, String repo, String baseTreeSha,
                             List<TreeUpdate> updates) {
        requireOwnerRepo(owner, repo);
        if (updates == null || updates.isEmpty()) {
            throw new IllegalArgumentException("At least one tree update is required");
        }
        JSONObject body = new JSONObject();
        try {
            if (baseTreeSha != null) {
                requireSha(baseTreeSha, "base tree");
                body.put("base_tree", baseTreeSha);
            }
            JSONArray arr = new JSONArray();
            for (TreeUpdate u : updates) {
                JSONObject e = new JSONObject();
                e.put("path", u.path());
                e.put("mode", u.mode());
                e.put("type", u.type());
                if (u.isDelete()) {
                    e.put("sha", JSONObject.NULL);
                } else {
                    requireSha(u.sha(), "blob");
                    e.put("sha", u.sha());
                }
                arr.put(e);
            }
            body.put("tree", arr);
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Failed to build request", 0, e);
        }
        ApiResponse r = execute("POST", urls.gitTrees(owner, repo), body, "creating tree",
                MAX_METADATA_BYTES);
        JSONObject obj = parseObject(r, "tree");
        return requireSha(obj.optString("sha"), "tree");
    }

    @Override
    public String createCommit(String owner, String repo, String message, String treeSha,
                               List<String> parentShas) {
        requireOwnerRepo(owner, repo);
        requireSha(treeSha, "tree");
        if (message == null || message.trim().isEmpty()) {
            throw new IllegalArgumentException("Commit message is required");
        }
        JSONObject body = new JSONObject();
        try {
            body.put("message", message);
            body.put("tree", treeSha);
            JSONArray parents = new JSONArray();
            if (parentShas != null) {
                for (String p : parentShas) {
                    parents.put(requireSha(p, "parent"));
                }
            }
            body.put("parents", parents);
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Failed to build request", 0, e);
        }
        ApiResponse r = execute("POST", urls.gitCommits(owner, repo), body, "creating commit",
                MAX_METADATA_BYTES);
        JSONObject obj = parseObject(r, "commit");
        return requireSha(obj.optString("sha"), "commit");
    }

    @Override
    public String updateRef(String owner, String repo, String branch, String newSha) {
        requireOwnerRepo(owner, repo);
        RepoLayout.validateBranch(branch);
        requireSha(newSha, "commit");
        JSONObject body = new JSONObject();
        try {
            body.put("sha", newSha);
            body.put("force", false);
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Failed to build request", 0, e);
        }
        ApiResponse r = execute("PATCH", urls.gitRefUpdate(owner, repo, branch), body,
                "updating branch", MAX_METADATA_BYTES);
        JSONObject obj = parseObject(r, "ref");
        String updated = refObjectSha(obj, 0);
        awaitRefVisible(owner, repo, branch, updated);
        return updated;
    }

    @Override
    public String createRef(String owner, String repo, String branch, String sha) {
        requireOwnerRepo(owner, repo);
        RepoLayout.validateBranch(branch);
        requireSha(sha, "commit");
        JSONObject body = new JSONObject();
        try {
            body.put("ref", "refs/heads/" + branch);
            body.put("sha", sha);
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Failed to build request", 0, e);
        }
        ApiResponse r = execute("POST", urls.gitRefs(owner, repo), body, "creating branch",
                MAX_METADATA_BYTES);
        JSONObject obj = parseObject(r, "ref");
        String created = refObjectSha(obj, 0);
        awaitRefVisible(owner, repo, branch, created);
        return created;
    }

    @Override
    public String createFile(String owner, String repo, String branch, String path,
                             byte[] content, String message) {
        requireOwnerRepo(owner, repo);
        RepoLayout.validateBranch(branch);
        RepoLayout.validateRepoPath(path);
        if (content == null) {
            throw new IllegalArgumentException("File content is required");
        }
        if (message == null || message.trim().isEmpty()) {
            throw new IllegalArgumentException("Commit message is required");
        }
        JSONObject body = new JSONObject();
        try {
            body.put("message", message);
            body.put("content", Base64.getEncoder().encodeToString(content));
            body.put("branch", branch);
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Failed to build request", 0, e);
        }
        ApiResponse r = execute("PUT", urls.contents(owner, repo, path), body,
                "initializing repository", MAX_METADATA_BYTES);
        JSONObject obj = parseObject(r, "file commit");
        JSONObject commit = obj.optJSONObject("commit");
        if (commit == null) {
            throw new GitHubException.InvalidResponse(
                    "Contents API response has no commit", r.status, null);
        }
        String commitSha = requireSha(commit.optString("sha", ""), "commit");
        awaitRefVisible(owner, repo, branch, commitSha);
        return commitSha;
    }

    /**
     * GitHub's ref reads can be briefly stale right after a ref write, so a
     * caller that reads immediately may see the previous head. Poll with short
     * bounded backoff until the written commit is visible; if it never becomes
     * visible within the budget we still return success because GitHub already
     * accepted the write (avoiding false failures / duplicate commits).
     */
    private void awaitRefVisible(String owner, String repo, String branch, String expectedSha) {
        for (int attempt = 0; attempt < REF_VISIBILITY_POLLS; attempt++) {
            String current;
            try {
                current = getRef(owner, repo, branch);
            } catch (GitHubException e) {
                if (attempt == REF_VISIBILITY_POLLS - 1) {
                    return;
                }
                current = null;
            }
            if (expectedSha.equals(current)) {
                return;
            }
            if (attempt == REF_VISIBILITY_POLLS - 1) {
                return;
            }
            long delay = REF_VISIBILITY_BASE_DELAY_MS << attempt;
            try {
                retryPolicy.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GitHubException.Cancelled("Interrupted while waiting for the branch update");
            }
        }
    }

    @Override
    public void close() {
        http.dispatcher().executorService().shutdown();
        http.connectionPool().evictAll();
    }

    // ---------------------------------------------------------------- transport

    private ApiResponse execute(String method, String url, JSONObject body, String what,
                                int maxResponseBytes) {
        int attempt = 0;
        while (true) {
            attempt++;
            GitHubException failure = null;
            Response response = null;
            try {
                Request.Builder builder = new Request.Builder()
                        .url(url)
                        .header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", "2022-11-28")
                        .header("User-Agent", "HubVault/" + Version.VERSION)
                        .header("Authorization", "Bearer " + token);
                if ("GET".equals(method)) {
                    builder.get();
                } else {
                    RequestBody requestBody = RequestBody.create(JSON,
                            body == null ? "{}" : body.toString());
                    builder.method(method, requestBody);
                }
                response = http.newCall(builder.build()).execute();
                int status = response.code();
                Headers headers = response.headers();
                String text = readBounded(response.body(), maxResponseBytes);
                if (status >= 200 && status < 300) {
                    return new ApiResponse(status, text);
                }
                failure = mapError(status, text, headers, clockMs.getAsLong());
            } catch (IOException e) {
                failure = new GitHubException.Network(
                        "Network error while " + what + ". Check your connection and try again.", e);
            } finally {
                if (response != null) {
                    response.close();
                }
            }
            long now = clockMs.getAsLong();
            long delay = retryPolicy.delayForAttempt(attempt, failure, now);
            if (delay < 0) {
                throw failure;
            }
            try {
                retryPolicy.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GitHubException.Cancelled("Transfer cancelled while waiting to retry");
            }
        }
    }

    private static String readBounded(ResponseBody body, int maxBytes) throws IOException {
        if (body == null) {
            return "";
        }
        long declared = body.contentLength();
        if (declared > maxBytes) {
            throw new GitHubException.InvalidResponse(
                    "GitHub response is larger than the allowed limit", 200, null);
        }
        try (InputStream in = body.byteStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                    declared > 0 ? (int) Math.min(declared, 64 * 1024) : 1024);
            byte[] buf = new byte[16 * 1024];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new GitHubException.InvalidResponse(
                            "GitHub response is larger than the allowed limit", 200, null);
                }
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static GitHubException mapError(int status, String body, Headers headers, long nowMs) {
        String message = githubMessage(body);
        String retryAfterHeader = headers == null ? null : headers.get("Retry-After");
        String resetHeader = headers == null ? null : headers.get("X-RateLimit-Reset");
        String remainingHeader = headers == null ? null : headers.get("X-RateLimit-Remaining");
        Long retryAfterMs = RetryPolicy.parseRetryAfterMillis(retryAfterHeader, nowMs);
        Long resetSec = RetryPolicy.parseRateLimitResetSeconds(resetHeader);
        String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
        boolean rateLimited = status == 429
                || (status == 403 && (retryAfterHeader != null
                || "0".equals(remainingHeader) || lower.contains("rate limit")));
        switch (status) {
            case 401:
                return new GitHubException.Auth(
                        "GitHub rejected the token (HTTP 401). It may be invalid or expired; "
                                + "update the access token in this vault.");
            case 403:
                if (rateLimited) {
                    return new GitHubException.RateLimit(rateLimitMessage(retryAfterMs, resetSec),
                            403, retryAfterMs, resetSec);
                }
                return new GitHubException.Forbidden(
                        "GitHub denied access (HTTP 403). The token needs the 'repo' scope and "
                                + "push access to this repository.");
            case 404:
                return new GitHubException.NotFound(
                        "Repository or object not found (HTTP 404). Check the owner/repo and "
                                + "that the token can access it.");
            case 409:
                return new GitHubException.Conflict(
                        "GitHub reported a conflict (HTTP 409): " + safeDetail(message), 409);
            case 422:
                return new GitHubException.Conflict(
                        "GitHub rejected the update (HTTP 422): " + safeDetail(message), 422);
            case 429:
                return new GitHubException.RateLimit(rateLimitMessage(retryAfterMs, resetSec),
                        429, retryAfterMs, resetSec);
            default:
                if (status >= 500) {
                    return new GitHubException.Server(
                            "GitHub is having trouble (HTTP " + status + "). Try again shortly.",
                            status, retryAfterMs);
                }
                return new GitHubException.Api(
                        "GitHub request failed (HTTP " + status + "): " + safeDetail(message),
                        status);
        }
    }

    private static String rateLimitMessage(Long retryAfterMs, Long resetSec) {
        StringBuilder sb = new StringBuilder("GitHub rate limit reached.");
        if (retryAfterMs != null) {
            long sec = (retryAfterMs + 999) / 1000;
            sb.append(" Retry in about ").append(sec).append(" seconds.");
        } else if (resetSec != null) {
            sb.append(" Rate limit resets at epoch ").append(resetSec).append(".");
        } else {
            sb.append(" Wait a minute and try again.");
        }
        return sb.toString();
    }

    private static String githubMessage(String body) {
        if (body == null || body.trim().isEmpty()) {
            return "";
        }
        try {
            Object parsed = new JSONTokener(body).nextValue();
            if (parsed instanceof JSONObject) {
                JSONObject obj = (JSONObject) parsed;
                Object msg = obj.opt("message");
                if (msg instanceof String) {
                    return sanitize((String) msg);
                }
            }
        } catch (JSONException ignored) {
            // Fall through to plain text.
        }
        return sanitize(body);
    }

    private static String sanitize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length() && sb.length() < MAX_ERROR_MESSAGE; i++) {
            char c = text.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? ' ' : c);
        }
        return sb.toString().trim();
    }

    private static String safeDetail(String message) {
        return message == null || message.isEmpty() ? "no detail provided" : message;
    }

    // ------------------------------------------------------------------ parsing

    private static JSONObject parseObject(ApiResponse r, String what) {
        try {
            Object parsed = new JSONTokener(r.body).nextValue();
            if (!(parsed instanceof JSONObject)) {
                throw new GitHubException.InvalidResponse(
                        "Unexpected GitHub " + what + " response", r.status, null);
            }
            return (JSONObject) parsed;
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse(
                    "Malformed GitHub " + what + " response", r.status, e);
        }
    }

    private static RepoInfo parseRepo(JSONObject obj) {
        try {
            String owner = "";
            JSONObject ownerObj = obj.optJSONObject("owner");
            if (ownerObj != null) {
                owner = ownerObj.optString("login", "");
            }
            String name = obj.optString("name", "");
            if (owner.isEmpty() || name.isEmpty()) {
                String full = obj.optString("full_name", "");
                int slash = full.indexOf('/');
                if (slash > 0) {
                    if (owner.isEmpty()) {
                        owner = full.substring(0, slash);
                    }
                    if (name.isEmpty()) {
                        name = full.substring(slash + 1);
                    }
                }
            }
            String defaultBranch = obj.optString("default_branch", "main");
            if (defaultBranch.isEmpty()) {
                defaultBranch = "main";
            }
            boolean privateRepo = obj.optBoolean("private", false);
            boolean archived = obj.optBoolean("archived", false);
            JSONObject perms = obj.optJSONObject("permissions");
            boolean push = perms != null && perms.optBoolean("push", false);
            boolean admin = perms != null && perms.optBoolean("admin", false);
            return new RepoInfo(owner, name, defaultBranch, privateRepo, push, admin, archived);
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Malformed repository response", 200, e);
        }
    }

    private static String refObjectSha(JSONObject refObj, int depth) {
        try {
            JSONObject object = refObj.optJSONObject("object");
            if (object == null) {
                throw new GitHubException.InvalidResponse("Ref response has no object", 200, null);
            }
            String sha = object.optString("sha", "");
            return requireSha(sha, "ref");
        } catch (JSONException e) {
            throw new GitHubException.InvalidResponse("Malformed ref response", 200, e);
        }
    }

    private static String requireSha(String value, String what) {
        if (!ChunkEntryShas.isSha1(value)) {
            throw new GitHubException.InvalidResponse(
                    "GitHub returned an invalid " + what + " SHA", 200, null);
        }
        return value;
    }

    private static void requireOwnerRepo(String owner, String repo) {
        RepoLayout.validateOwner(owner);
        RepoLayout.validateRepo(repo);
    }

    private static final class ChunkEntryShas {
        private static boolean isSha1(String value) {
            if (value == null || value.length() != 40) {
                return false;
            }
            for (int i = 0; i < 40; i++) {
                char c = value.charAt(i);
                if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final class ApiResponse {
        final int status;
        final String body;

        ApiResponse(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    /** Minimal JSON tokenizer: org.json's JSONTokener is not public in all releases. */
    private static final class JSONTokener {
        private final String source;
        private int pos;

        JSONTokener(String source) {
            this.source = source == null ? "" : source;
        }

        Object nextValue() throws JSONException {
            while (pos < source.length() && Character.isWhitespace(source.charAt(pos))) {
                pos++;
            }
            if (pos >= source.length()) {
                throw new JSONException("Empty JSON document");
            }
            char c = source.charAt(pos);
            if (c == '{') {
                return parseObject();
            }
            if (c == '[') {
                return parseArray();
            }
            throw new JSONException("Expected JSON object or array");
        }

        private JSONObject parseObject() throws JSONException {
            JSONObject obj = new JSONObject();
            pos++; // {
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return obj;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                pos++;
                skipWhitespace();
                obj.put(key, parseValue());
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                expect('}');
                pos++;
                return obj;
            }
        }

        private JSONArray parseArray() throws JSONException {
            JSONArray arr = new JSONArray();
            pos++; // [
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return arr;
            }
            while (true) {
                skipWhitespace();
                arr.put(parseValue());
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                expect(']');
                pos++;
                return arr;
            }
        }

        private Object parseValue() throws JSONException {
            skipWhitespace();
            if (pos >= source.length()) {
                throw new JSONException("Unexpected end of JSON");
            }
            char c = source.charAt(pos);
            if (c == '{') {
                return parseObject();
            }
            if (c == '[') {
                return parseArray();
            }
            if (c == '"') {
                return parseString();
            }
            if (source.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (source.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            if (source.startsWith("null", pos)) {
                pos += 4;
                return JSONObject.NULL;
            }
            return parseNumber();
        }

        private String parseString() throws JSONException {
            expect('"');
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < source.length()) {
                char c = source.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= source.length()) {
                        throw new JSONException("Bad escape");
                    }
                    char e = source.charAt(pos++);
                    switch (e) {
                        case '"':
                        case '\\':
                        case '/':
                            sb.append(e);
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u':
                            if (pos + 4 > source.length()) {
                                throw new JSONException("Bad unicode escape");
                            }
                            sb.append((char) Integer.parseInt(
                                    source.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new JSONException("Bad escape");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new JSONException("Unterminated string");
        }

        private Object parseNumber() throws JSONException {
            int start = pos;
            while (pos < source.length()
                    && "+-0123456789.eE".indexOf(source.charAt(pos)) >= 0) {
                pos++;
            }
            if (start == pos) {
                throw new JSONException("Unexpected character");
            }
            String num = source.substring(start, pos);
            try {
                if (num.indexOf('.') >= 0 || num.indexOf('e') >= 0 || num.indexOf('E') >= 0) {
                    return Double.valueOf(num);
                }
                return Long.valueOf(num);
            } catch (NumberFormatException e) {
                throw new JSONException("Bad number: " + num);
            }
        }

        private void expect(char expected) throws JSONException {
            if (pos >= source.length() || source.charAt(pos) != expected) {
                throw new JSONException("Expected '" + expected + "'");
            }
        }

        private boolean peek(char c) {
            return pos < source.length() && source.charAt(pos) == c;
        }

        private void skipWhitespace() {
            while (pos < source.length() && Character.isWhitespace(source.charAt(pos))) {
                pos++;
            }
        }
    }
}
