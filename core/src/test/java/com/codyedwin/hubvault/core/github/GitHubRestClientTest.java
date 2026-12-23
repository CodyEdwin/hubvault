package com.codyedwin.hubvault.core.github;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import com.codyedwin.hubvault.core.github.LocalGitHubHttpServer.Resp;

public class GitHubRestClientTest {
    private static final String TOKEN = "ghp_test_secret_token_123456";
    private static final String SHA_A = "1111111111111111111111111111111111111111";
    private static final String SHA_B = "2222222222222222222222222222222222222222";
    private static final String SHA_C = "3333333333333333333333333333333333333333";
    private static final String SHA_D = "4444444444444444444444444444444444444444";

    private static final class RecordingSleeper implements RetryPolicy.Sleeper {
        final List<Long> sleeps = new ArrayList<>();

        @Override
        public void sleep(long millis) {
            sleeps.add(millis);
        }
    }

    private GitHubRestClient client(LocalGitHubHttpServer server, RetryPolicy policy,
                                    RecordingSleeper sleeper, long nowMs) {
        return new GitHubRestClient(server.baseUrl(), TOKEN, policy, () -> nowMs);
    }

    private RetryPolicy policy(int attempts, RecordingSleeper sleeper) {
        return new RetryPolicy(attempts, 250, 8000, 60_000, sleeper);
    }

    @Test
    public void getRepoParsesMetadataAndSendsStandardHeaders() throws Exception {
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(200,
                "{\"name\":\"hubvault\",\"owner\":{\"login\":\"CodyEdwin\"},"
                        + "\"default_branch\":\"main\",\"private\":true,\"archived\":false,"
                        + "\"permissions\":{\"push\":true,\"admin\":true,\"pull\":true}}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            RepoInfo info = c.getRepo("CodyEdwin", "hubvault");
            assertEquals("CodyEdwin", info.owner());
            assertEquals("hubvault", info.name());
            assertEquals("CodyEdwin/hubvault", info.fullName());
            assertEquals("main", info.defaultBranch());
            assertTrue(info.isPrivate());
            assertTrue(info.canPush());
            assertTrue(info.canAdmin());
            assertFalse(info.isArchived());

            LocalGitHubHttpServer.Req req = server.requests().get(0);
            assertEquals("GET", req.method);
            assertEquals("/repos/CodyEdwin/hubvault", req.path);
            assertEquals("Bearer " + TOKEN, req.header("Authorization"));
            assertEquals("application/vnd.github+json", req.header("Accept"));
            assertEquals("2022-11-28", req.header("X-GitHub-Api-Version"));
            assertTrue(req.header("User-Agent").startsWith("HubVault/"));
        }
    }

    @Test
    public void repoWithoutPushPermissionIsReportedAsReadOnly() throws Exception {
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(200,
                "{\"full_name\":\"org/repo\",\"private\":false,"
                        + "\"permissions\":{\"push\":false,\"admin\":false}}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            RepoInfo info = c.getRepo("org", "repo");
            assertEquals("org", info.owner());
            assertEquals("repo", info.name());
            assertEquals("main", info.defaultBranch());
            assertFalse(info.canPush());
            assertFalse(info.isPrivate());
        }
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(200,
                "{\"full_name\":\"org/repo\"}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            assertFalse(c.getRepo("org", "repo").canPush());
        }
    }

    @Test
    public void createPrivateRepoPostsToUserRepos() throws Exception {
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(201,
                "{\"name\":\"hubvault-e2e\",\"owner\":{\"login\":\"CodyEdwin\"},"
                        + "\"private\":true,\"default_branch\":\"main\","
                        + "\"permissions\":{\"push\":true,\"admin\":true}}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            RepoInfo info = c.createPrivateRepo("hubvault-e2e", "test repo");
            assertEquals("CodyEdwin", info.owner());
            assertTrue(info.isPrivate());
            LocalGitHubHttpServer.Req req = server.requests().get(0);
            assertEquals("POST", req.method);
            assertEquals("/user/repos", req.path);
            JSONObject sent = new JSONObject(req.body);
            assertEquals("hubvault-e2e", sent.getString("name"));
            assertTrue(sent.getBoolean("private"));
            assertFalse(sent.getBoolean("auto_init"));
            assertEquals("test repo", sent.getString("description"));
        }
    }

    @Test
    public void getRefHandlesMissingEmptyAndAmbiguousRefs() throws Exception {
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req ->
                new Resp(404, "{\"message\":\"Not Found\"}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            assertNull(c.getRef("o", "r", "main"));
        }
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req ->
                new Resp(409, "{\"message\":\"Git Repository is empty.\"}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            assertNull(c.getRef("o", "r", "main"));
        }
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(200,
                "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\"" + SHA_A + "\",\"type\":\"commit\"}}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            assertEquals(SHA_A, c.getRef("o", "r", "main"));
            assertEquals("/repos/o/r/git/ref/heads/main", server.requests().get(0).path);
        }
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(200,
                "[{\"ref\":\"refs/heads/main-old\",\"object\":{\"sha\":\"" + SHA_A + "\"}},"
                        + "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\"" + SHA_B + "\"}}]"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            assertEquals(SHA_B, c.getRef("o", "r", "main"));
        }
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(200,
                "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\"not-a-sha\"}}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            try {
                c.getRef("o", "r", "main");
                fail("Expected invalid response");
            } catch (GitHubException.InvalidResponse expected) {
            }
        }
    }

    @Test
    public void commitAndTreeResponsesAreParsed() throws Exception {
        AtomicInteger call = new AtomicInteger();
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> {
            if (call.getAndIncrement() == 0) {
                return new Resp(200, "{\"sha\":\"" + SHA_D + "\",\"tree\":{\"sha\":\"" + SHA_B + "\"},"
                        + "\"parents\":[{\"sha\":\"" + SHA_A + "\"}],\"message\":\"hello\"}");
            }
            return new Resp(200, "{\"sha\":\"" + SHA_B + "\",\"truncated\":false,\"tree\":["
                    + "{\"path\":\"a.txt\",\"mode\":\"100644\",\"type\":\"blob\",\"sha\":\"" + SHA_A + "\",\"size\":12},"
                    + "{\"path\":\"dir\",\"mode\":\"040000\",\"type\":\"tree\",\"sha\":\"" + SHA_C + "\"}]}");
        });
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            GitCommit commit = c.getCommit("o", "r", SHA_D);
            assertEquals(SHA_D, commit.sha());
            assertEquals(SHA_B, commit.treeSha());
            assertEquals(Collections.singletonList(SHA_A), commit.parentShas());
            assertEquals("hello", commit.message());

            GitTree tree = c.getTree("o", "r", SHA_B, true);
            assertEquals(SHA_B, tree.sha());
            assertFalse(tree.isTruncated());
            assertEquals(2, tree.entries().size());
            assertTrue(tree.entries().get(0).isBlob());
            assertEquals("a.txt", tree.entries().get(0).path());
            assertEquals(12, tree.entries().get(0).size());
            assertEquals("040000", tree.entries().get(1).mode());
            assertEquals(-1, tree.entries().get(1).size());
            assertEquals("recursive=1", server.requests().get(1).query);
        }
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(200,
                "{\"sha\":\"" + SHA_B + "\",\"truncated\":true,\"tree\":[]}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            assertTrue(c.getTree("o", "r", SHA_B, true).isTruncated());
        }
    }

    @Test
    public void blobUploadAndDownloadRoundTripWithBase64() throws Exception {
        byte[] payload = new byte[4096 + 3];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i * 13 + 1);
        }
        String encodedWithNewlines = Base64.getMimeEncoder(76, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(payload);
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> {
            if ("POST".equals(req.method)) {
                return new Resp(201, "{\"sha\":\"" + SHA_A + "\"}");
            }
            return new Resp(200, "{\"sha\":\"" + SHA_A + "\",\"encoding\":\"base64\",\"content\":"
                    + JSONObject.quote(encodedWithNewlines) + "}");
        }); GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            String sha = c.createBlob("o", "r", payload);
            assertEquals(SHA_A, sha);
            LocalGitHubHttpServer.Req post = server.requests().get(0);
            assertEquals("POST", post.method);
            assertEquals("/repos/o/r/git/blobs", post.path);
            JSONObject body = new JSONObject(post.body);
            assertEquals("base64", body.getString("encoding"));
            assertArrayEquals(payload, Base64.getDecoder().decode(body.getString("content")));

            byte[] downloaded = c.getBlob("o", "r", SHA_A);
            assertArrayEquals(payload, downloaded);
            assertEquals("/repos/o/r/git/blobs/" + SHA_A, server.requests().get(1).path);
        }
    }

    @Test
    public void treeCommitAndRefWritesSerializeCorrectPayloads() throws Exception {
        AtomicInteger n = new AtomicInteger();
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> {
            switch (n.getAndIncrement()) {
                case 0:
                    return new Resp(201, "{\"sha\":\"" + SHA_B + "\"}");
                case 1:
                    return new Resp(201, "{\"sha\":\"" + SHA_C + "\"}");
                case 2:
                    return new Resp(201, "{\"sha\":\"" + SHA_D + "\"}");
                case 3: // PATCH ref response
                case 4: // visibility poll after PATCH
                case 5: // POST createRef response
                case 6: // visibility poll after POST
                    return new Resp(200, "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\"" + SHA_D + "\"}}");
                default:
                    return new Resp(201, "{\"sha\":\"" + SHA_A + "\"}");
            }
        });
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            String tree = c.createTree("o", "r", SHA_A, Arrays.asList(
                    TreeUpdate.put("hubvault/files/x/chunks/000000.bin", SHA_B),
                    TreeUpdate.delete("hubvault/files/x/chunks/000001.bin")));
            assertEquals(SHA_B, tree);
            JSONObject treeBody = new JSONObject(server.requests().get(0).body);
            assertEquals(SHA_A, treeBody.getString("base_tree"));
            JSONArray entries = treeBody.getJSONArray("tree");
            assertEquals(2, entries.length());
            assertEquals("000000.bin", entries.getJSONObject(0).getString("path").split("/")[4]);
            assertEquals("100644", entries.getJSONObject(0).getString("mode"));
            assertEquals("blob", entries.getJSONObject(0).getString("type"));
            assertEquals(SHA_B, entries.getJSONObject(0).getString("sha"));
            assertTrue(entries.getJSONObject(1).isNull("sha"));
            assertTrue(server.requests().get(0).path.equals("/repos/o/r/git/trees"));

            String rootTree = c.createTree("o", "r", null,
                    Collections.singletonList(TreeUpdate.put("a.txt", SHA_B)));
            assertEquals(SHA_C, rootTree);
            assertFalse(new JSONObject(server.requests().get(1).body).has("base_tree"));

            String commit = c.createCommit("o", "r", "msg", SHA_C,
                    Collections.singletonList(SHA_D));
            assertEquals(SHA_D, commit);
            JSONObject commitBody = new JSONObject(server.requests().get(2).body);
            assertEquals("msg", commitBody.getString("message"));
            assertEquals(SHA_C, commitBody.getString("tree"));
            assertEquals(SHA_D, commitBody.getJSONArray("parents").getString(0));

            String updated = c.updateRef("o", "r", "main", SHA_D);
            assertEquals(SHA_D, updated);
            LocalGitHubHttpServer.Req patch = server.requests().get(3);
            assertEquals("PATCH", patch.method);
            assertEquals("/repos/o/r/git/refs/heads/main", patch.path);
            JSONObject patchBody = new JSONObject(patch.body);
            assertEquals(SHA_D, patchBody.getString("sha"));
            assertFalse(patchBody.getBoolean("force"));

            String created = c.createRef("o", "r", "feature/x", SHA_D);
            assertEquals(SHA_D, created);
            LocalGitHubHttpServer.Req post = server.requests().get(5);
            assertEquals("POST", post.method);
            assertEquals("/repos/o/r/git/refs", post.path);
            JSONObject refBody = new JSONObject(post.body);
            assertEquals("refs/heads/feature/x", refBody.getString("ref"));
            assertEquals(SHA_D, refBody.getString("sha"));

            // Root commit with no parents.
            c.createCommit("o", "r", "first", SHA_C, Collections.<String>emptyList());
            assertTrue(new JSONObject(server.requests().get(7).body)
                    .getJSONArray("parents").length() == 0);
        }
    }

    @Test
    public void httpErrorsMapToTypedExceptions() throws Exception {
        assertMapped(401, "{\"message\":\"Bad credentials\"}", null, GitHubException.Auth.class);
        assertMapped(403, "{\"message\":\"Resource not accessible by integration\"}", null,
                GitHubException.Forbidden.class);
        assertMapped(404, "{\"message\":\"Not Found\"}", null, GitHubException.NotFound.class);
        assertMapped(409, "{\"message\":\"Conflict\"}", null, GitHubException.Conflict.class);
        assertMapped(422, "{\"message\":\"Update is not a fast forward\"}", null,
                GitHubException.Conflict.class);
        assertMapped(429, "{\"message\":\"rate limited\"}", null, GitHubException.RateLimit.class);
        assertMapped(503, "{\"message\":\"unavailable\"}", null, GitHubException.Server.class);
        assertMapped(400, "{\"message\":\"bad request\"}", null, GitHubException.Api.class);
        assertMapped(403, "{\"message\":\"API rate limit exceeded\"}", null,
                GitHubException.RateLimit.class);
        assertMapped(200, "not json", null, GitHubException.InvalidResponse.class);
    }

    private void assertMapped(int status, String body, String unused,
                              Class<? extends GitHubException> type) throws Exception {
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req ->
                new Resp(status, body));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            try {
                c.getRepo("o", "r");
                fail("Expected " + type.getSimpleName() + " for " + status);
            } catch (GitHubException e) {
                assertTrue("Got " + e.getClass() + " for " + status, type.isInstance(e));
                assertFalse("Token leaked in message", e.getMessage().contains(TOKEN));
                assertFalse("Token leaked in toString", e.toString().contains(TOKEN));
                assertNotNull(e.getMessage());
            }
        }
    }

    @Test
    public void rateLimitWithoutHeadersIsDetectedByStatusAndRemaining() throws Exception {
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(403,
                "{\"message\":\"You have exceeded a secondary rate limit\"}")
                .header("X-RateLimit-Remaining", "0")
                .header("X-RateLimit-Reset", "1000042"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 1_000_000)) {
            try {
                c.getRepo("o", "r");
                fail();
            } catch (GitHubException.RateLimit e) {
                assertEquals(Long.valueOf(1_000_042L), e.rateLimitResetEpochSeconds());
                assertNull(e.retryAfterMillis());
            }
        }
    }

    @Test
    public void retriesServerErrorsWithExponentialBackoff() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        RecordingSleeper sleeper = new RecordingSleeper();
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> {
            int n = calls.incrementAndGet();
            if (n == 1) {
                return new Resp(500, "{\"message\":\"oops\"}");
            }
            if (n == 2) {
                return new Resp(502, "{\"message\":\"bad gateway\"}");
            }
            return new Resp(200, "{\"full_name\":\"o/r\"}");
        }); GitHubRestClient c = client(server, policy(4, sleeper), sleeper, 0)) {
            RepoInfo info = c.getRepo("o", "r");
            assertEquals("o/r", info.fullName());
            assertEquals(3, server.requestCount());
            assertEquals(Arrays.asList(250L, 500L), sleeper.sleeps);
        }
    }

    @Test
    public void retriesHonourRetryAfterAndRateLimitReset() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        RecordingSleeper sleeper = new RecordingSleeper();
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> {
            if (calls.getAndIncrement() == 0) {
                return new Resp(429, "{\"message\":\"slow down\"}").header("Retry-After", "2");
            }
            return new Resp(200, "{\"full_name\":\"o/r\"}");
        }); GitHubRestClient c = client(server, policy(4, sleeper), sleeper, 0)) {
            assertEquals("o/r", c.getRepo("o", "r").fullName());
            assertEquals(Collections.singletonList(2000L), sleeper.sleeps);
        }

        AtomicInteger calls2 = new AtomicInteger();
        RecordingSleeper sleeper2 = new RecordingSleeper();
        long now = 1_000_000L;
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> {
            if (calls2.getAndIncrement() == 0) {
                return new Resp(403, "{\"message\":\"API rate limit exceeded\"}")
                        .header("X-RateLimit-Remaining", "0")
                        .header("X-RateLimit-Reset", String.valueOf((now / 1000) + 30));
            }
            return new Resp(200, "{\"full_name\":\"o/r\"}");
        }); GitHubRestClient c = client(server, policy(4, sleeper2), sleeper2, now)) {
            assertEquals("o/r", c.getRepo("o", "r").fullName());
            assertEquals(Collections.singletonList(30_000L), sleeper2.sleeps);
        }
    }

    @Test
    public void givesUpAfterMaxAttemptsAndNeverRetriesTooLongRateLimits() throws Exception {
        RecordingSleeper sleeper = new RecordingSleeper();
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req ->
                new Resp(503, "{\"message\":\"down\"}"));
             GitHubRestClient c = client(server, policy(3, sleeper), sleeper, 0)) {
            try {
                c.getRepo("o", "r");
                fail();
            } catch (GitHubException.Server e) {
                assertEquals(503, e.statusCode());
            }
            assertEquals(3, server.requestCount());
            assertEquals(Arrays.asList(250L, 500L), sleeper.sleeps);
        }

        RecordingSleeper sleeper2 = new RecordingSleeper();
        long now = 1_000_000L;
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(403,
                "{\"message\":\"API rate limit exceeded\"}")
                .header("X-RateLimit-Remaining", "0")
                .header("X-RateLimit-Reset", String.valueOf((now / 1000) + 3600)));
             GitHubRestClient c = client(server, policy(4, sleeper2), sleeper2, now)) {
            try {
                c.getRepo("o", "r");
                fail();
            } catch (GitHubException.RateLimit e) {
                assertEquals(Long.valueOf((now / 1000) + 3600), e.rateLimitResetEpochSeconds());
            }
            assertEquals(1, server.requestCount());
            assertTrue(sleeper2.sleeps.isEmpty());
        }
    }

    @Test
    public void droppedConnectionBecomesNetworkErrorAndIsRetried() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        RecordingSleeper sleeper = new RecordingSleeper();
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> {
            if (calls.getAndIncrement() == 0) {
                return new Resp(0, "", true);
            }
            return new Resp(200, "{\"full_name\":\"o/r\"}");
        }); GitHubRestClient c = client(server, policy(3, sleeper), sleeper, 0)) {
            assertEquals("o/r", c.getRepo("o", "r").fullName());
            assertEquals(2, server.requestCount());
            assertEquals(Collections.singletonList(250L), sleeper.sleeps);
        }

        // Exhausted network retries surface Network, not a raw IOException.
        RecordingSleeper sleeper2 = new RecordingSleeper();
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req ->
                new Resp(0, "", true));
             GitHubRestClient c = client(server, policy(2, sleeper2), sleeper2, 0)) {
            try {
                c.getRepo("o", "r");
                fail();
            } catch (GitHubException.Network e) {
                assertTrue(e.getMessage().contains("Network error"));
            }
            assertEquals(2, server.requestCount());
        }
    }

    @Test
    public void createFileUsesContentsApiForEmptyRepoBootstrap() throws Exception {
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> new Resp(201,
                "{\"content\":{\"path\":\"hubvault/.hubvault\"},"
                        + "\"commit\":{\"sha\":\"" + SHA_D + "\"}}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            byte[] content = "{\"format\":\"hubvault/1\"}\n".getBytes(StandardCharsets.UTF_8);
            String sha = c.createFile("CodyEdwin", "hubvault-e2e", "main",
                    "hubvault/.hubvault", content, "HubVault: initialize vault storage");
            assertEquals(SHA_D, sha);
            LocalGitHubHttpServer.Req req = server.requests().get(0);
            assertEquals("PUT", req.method);
            assertEquals("/repos/CodyEdwin/hubvault-e2e/contents/hubvault/.hubvault", req.path);
            JSONObject body = new JSONObject(req.body);
            assertEquals("main", body.getString("branch"));
            assertEquals("HubVault: initialize vault storage", body.getString("message"));
            assertArrayEquals(content, Base64.getDecoder().decode(body.getString("content")));
        }
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req ->
                new Resp(409, "{\"message\":\"Git Repository is empty.\"}"));
             GitHubRestClient c = client(server, RetryPolicy.noRetry(), new RecordingSleeper(), 0)) {
            assertThrows(GitHubException.Conflict.class, () -> c.createFile("o", "r", "main",
                    "p/.hubvault", new byte[] {1}, "msg"));
        }
    }

    @Test
    public void updateRefPollsUntilStaleRefReadSeesTheNewCommit() throws Exception {
        AtomicInteger gets = new AtomicInteger();
        RecordingSleeper sleeper = new RecordingSleeper();
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> {
            if ("PATCH".equals(req.method)) {
                return new Resp(200, "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\""
                        + SHA_A + "\"}}");
            }
            if ("GET".equals(req.method) && getCalls(gets, req)) {
                return new Resp(200, "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\""
                        + SHA_B + "\"}}");
            }
            return new Resp(200, "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\""
                    + SHA_A + "\"}}");
        }); GitHubRestClient c = client(server, policy(4, sleeper), sleeper, 0)) {
            // First lookup returns the stale head, second lookup is fresh, third call is
            // the poll inside createRef; simulate two stale reads in a row.
            String updated = c.updateRef("o", "r", "main", SHA_A);
            assertEquals(SHA_A, updated);
            assertEquals(Arrays.asList(100L), sleeper.sleeps);
            assertEquals(3, server.requestCount());
        }
    }

    private static boolean getCalls(AtomicInteger gets, LocalGitHubHttpServer.Req req) {
        // poll #0 stale, poll #1 fresh
        return gets.getAndIncrement() == 0;
    }

    @Test
    public void createFilePollsForBootstrapVisibilityAndStillReturnsTheCommit() throws Exception {
        AtomicInteger gets = new AtomicInteger();
        RecordingSleeper sleeper = new RecordingSleeper();
        try (LocalGitHubHttpServer server = new LocalGitHubHttpServer(req -> {
            if ("PUT".equals(req.method)) {
                return new Resp(201, "{\"commit\":{\"sha\":\"" + SHA_C + "\"}}");
            }
            if (gets.getAndIncrement() == 0) {
                return new Resp(404, "{\"message\":\"Not Found\"}");
            }
            return new Resp(200, "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\""
                    + SHA_C + "\"}}");
        }); GitHubRestClient c = client(server, policy(4, sleeper), sleeper, 0)) {
            String sha = c.createFile("o", "r", "main", "hubvault/.hubvault",
                    new byte[] {1}, "bootstrap");
            assertEquals(SHA_C, sha);
            assertEquals(Arrays.asList(100L), sleeper.sleeps);
        }
    }

    @Test
    public void clientValidatesConstructorArguments() {
        try {
            new GitHubRestClient(null);
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            new GitHubRestClient("   ");
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            new GitHubRestClient("http://evil.example.com", "tok", RetryPolicy.noRetry(),
                    System::currentTimeMillis);
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            new GitHubRestClient("https://api.github.com", "tok", null,
                    System::currentTimeMillis);
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try (GitHubRestClient c = new GitHubRestClient("https://api.github.com", "tok",
                RetryPolicy.noRetry(), System::currentTimeMillis)) {
            assertThrows(com.codyedwin.hubvault.core.layout.LayoutException.class,
                    () -> c.getRepo("bad/owner", "r"));
            assertThrows(IllegalArgumentException.class, () -> c.createBlob("o", "r", null));
            assertThrows(IllegalArgumentException.class,
                    () -> c.createTree("o", "r", null, Collections.<TreeUpdate>emptyList()));
            assertThrows(IllegalArgumentException.class,
                    () -> c.createCommit("o", "r", " ", SHA_A, Collections.<String>emptyList()));
            assertThrows(com.codyedwin.hubvault.core.layout.LayoutException.class,
                    () -> c.updateRef("o", "r", "../main", SHA_A));
        }
    }
}
