package com.codyedwin.hubvault.core.github;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class RetryPolicyTest {
    private static final class Recorder implements RetryPolicy.Sleeper {
        final List<Long> sleeps = new ArrayList<>();

        @Override
        public void sleep(long millis) {
            sleeps.add(millis);
        }
    }

    @Test
    public void defaultsAndValidation() {
        RetryPolicy p = RetryPolicy.defaults();
        assertEquals(4, p.maxAttempts());
        assertEquals(8000, p.maxDelayMs());
        assertEquals(60000, p.maxRateLimitWaitMs());
        assertEquals(1, RetryPolicy.noRetry().maxAttempts());
        try {
            new RetryPolicy(0, 1, 2, 3, m -> { });
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            new RetryPolicy(2, 10, 5, 3, m -> { });
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            new RetryPolicy(2, 10, 20, -1, m -> { });
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            new RetryPolicy(2, 10, 20, 30, null);
            fail();
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void backoffDoublesAndIsBounded() throws Exception {
        Recorder sleeper = new Recorder();
        RetryPolicy p = new RetryPolicy(5, 250, 1000, 60000, sleeper);
        GitHubException server = new GitHubException.Server("boom", 502, null);
        assertEquals(250, p.delayForAttempt(1, server, 0));
        assertEquals(500, p.delayForAttempt(2, server, 0));
        assertEquals(1000, p.delayForAttempt(3, server, 0));
        assertEquals(1000, p.delayForAttempt(4, server, 0));
        assertEquals(-1, p.delayForAttempt(5, server, 0));
        assertEquals(-1, p.delayForAttempt(0, server, 0));
        assertEquals(-1, p.delayForAttempt(1, null, 0));

        GitHubException net = new GitHubException.Network("offline", null);
        assertEquals(250, p.delayForAttempt(1, net, 0));
        p.sleep(0);
        p.sleep(125);
        assertEquals(Arrays.asList(125L), sleeper.sleeps);
    }

    @Test
    public void nonRetryableErrorsAreNeverRetried() {
        RetryPolicy p = new RetryPolicy(5, 100, 1000, 60000, m -> { });
        assertEquals(-1, p.delayForAttempt(1, new GitHubException.Auth("x"), 0));
        assertEquals(-1, p.delayForAttempt(1, new GitHubException.Forbidden("x"), 0));
        assertEquals(-1, p.delayForAttempt(1, new GitHubException.NotFound("x"), 0));
        assertEquals(-1, p.delayForAttempt(1, new GitHubException.Conflict("x", 422), 0));
        assertEquals(-1, p.delayForAttempt(1, new GitHubException.Api("x", 400), 0));
        assertEquals(-1, p.delayForAttempt(1, new GitHubException.InvalidResponse("x", 0, null), 0));
        assertEquals(-1, p.delayForAttempt(1, new GitHubException.Cancelled("x"), 0));
        assertTrue(RetryPolicy.isRetryable(new GitHubException.Server("x", 500, null)));
        assertTrue(RetryPolicy.isRetryable(new GitHubException.RateLimit("x", 429, null, null)));
        assertTrue(RetryPolicy.isRetryable(new GitHubException.Network("x", null)));
        assertFalse(RetryPolicy.isRetryable(new GitHubException.Conflict("x", 409)));
    }

    @Test
    public void rateLimitHonoursRetryAfterAndReset() {
        RetryPolicy p = new RetryPolicy(5, 100, 8000, 60_000, m -> { });
        GitHubException.RateLimit retryAfter =
                new GitHubException.RateLimit("rl", 429, 3_000L, null);
        assertEquals(3_000, p.delayForAttempt(1, retryAfter, 1_000_000));

        GitHubException.RateLimit reset =
                new GitHubException.RateLimit("rl", 403, null, 1_042L);
        assertEquals(42_000, p.delayForAttempt(1, reset, 1_000_000));
        // Reset already in the past -> retry immediately.
        assertEquals(0, p.delayForAttempt(1, reset, 1_050_000));

        // Retry-After wins over reset when both exist.
        GitHubException.RateLimit both =
                new GitHubException.RateLimit("rl", 429, 2_000L, 1_042L);
        assertEquals(2_000, p.delayForAttempt(1, both, 1_000_000));

        // A wait above the ceiling is not retried early.
        GitHubException.RateLimit tooLong =
                new GitHubException.RateLimit("rl", 403, null, 1_120L);
        assertEquals(-1, p.delayForAttempt(1, tooLong, 1_000_000));

        // No metadata -> exponential fallback.
        GitHubException.RateLimit bare = new GitHubException.RateLimit("rl", 429, null, null);
        assertEquals(100, p.delayForAttempt(1, bare, 0));
        assertEquals(200, p.delayForAttempt(2, bare, 0));

        // Server with Retry-After honours the header too.
        GitHubException.Server server = new GitHubException.Server("s", 503, 5_000L);
        assertEquals(5_000, p.delayForAttempt(1, server, 0));
        GitHubException.Server serverTooLong = new GitHubException.Server("s", 503, 120_000L);
        assertEquals(-1, p.delayForAttempt(1, serverTooLong, 0));
        assertEquals(100, p.delayForAttempt(1, new GitHubException.Server("s", 500, null), 0));
    }

    @Test
    public void retryAfterParsingSupportsSecondsAndHttpDates() {
        assertEquals(Long.valueOf(7000), RetryPolicy.parseRetryAfterMillis("7", 0));
        assertEquals(Long.valueOf(0), RetryPolicy.parseRetryAfterMillis("0", 0));
        assertNull(RetryPolicy.parseRetryAfterMillis("-1", 0));
        assertNull(RetryPolicy.parseRetryAfterMillis(null, 0));
        assertNull(RetryPolicy.parseRetryAfterMillis("", 0));
        assertNull(RetryPolicy.parseRetryAfterMillis("garbage", 0));

        long now = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli();
        String date = DateTimeFormatter.RFC_1123_DATE_TIME
                .withZone(ZoneOffset.UTC)
                .format(Instant.parse("2026-12-23T10:00:30Z"));
        assertEquals(Long.valueOf(30_000), RetryPolicy.parseRetryAfterMillis(date, now));
        String past = DateTimeFormatter.RFC_1123_DATE_TIME
                .withZone(ZoneOffset.UTC)
                .format(Instant.parse("2026-12-23T09:59:00Z"));
        assertEquals(Long.valueOf(0), RetryPolicy.parseRetryAfterMillis(past, now));

        assertEquals(Long.valueOf(1_700_000_000L),
                RetryPolicy.parseRateLimitResetSeconds(" 1700000000 "));
        assertNull(RetryPolicy.parseRateLimitResetSeconds("abc"));
        assertNull(RetryPolicy.parseRateLimitResetSeconds("-5"));
        assertNull(RetryPolicy.parseRateLimitResetSeconds(null));
    }
}
