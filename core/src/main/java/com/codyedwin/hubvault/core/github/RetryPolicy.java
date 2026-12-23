package com.codyedwin.hubvault.core.github;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * Retry and backoff policy for GitHub API calls.
 *
 * <p>Transient failures (network, 5xx, rate limits) are retried with
 * exponential backoff. Rate limits honour {@code Retry-After} (seconds or
 * HTTP-date) and {@code X-RateLimit-Reset}; when the required wait exceeds the
 * configured ceiling the call is not retried early - the typed
 * {@link GitHubException.RateLimit} surfaces with the reset time so the app
 * can tell the user when to retry.</p>
 */
public final class RetryPolicy {
    public static final int DEFAULT_MAX_ATTEMPTS = 4;
    public static final long DEFAULT_BASE_DELAY_MS = 250;
    public static final long DEFAULT_MAX_DELAY_MS = 8_000;
    public static final long DEFAULT_MAX_RATE_LIMIT_WAIT_MS = 60_000;

    /** Injectable sleep so tests never actually wait. */
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final int maxAttempts;
    private final long baseDelayMs;
    private final long maxDelayMs;
    private final long maxRateLimitWaitMs;
    private final Sleeper sleeper;

    public RetryPolicy(int maxAttempts, long baseDelayMs, long maxDelayMs,
                       long maxRateLimitWaitMs, Sleeper sleeper) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        if (baseDelayMs < 0 || maxDelayMs < baseDelayMs || maxRateLimitWaitMs < 0) {
            throw new IllegalArgumentException("Invalid retry delays");
        }
        if (sleeper == null) {
            throw new IllegalArgumentException("Sleeper is required");
        }
        this.maxAttempts = maxAttempts;
        this.baseDelayMs = baseDelayMs;
        this.maxDelayMs = maxDelayMs;
        this.maxRateLimitWaitMs = maxRateLimitWaitMs;
        this.sleeper = sleeper;
    }

    public static RetryPolicy defaults() {
        return new RetryPolicy(DEFAULT_MAX_ATTEMPTS, DEFAULT_BASE_DELAY_MS, DEFAULT_MAX_DELAY_MS,
                DEFAULT_MAX_RATE_LIMIT_WAIT_MS, Thread::sleep);
    }

    public static RetryPolicy noRetry() {
        return new RetryPolicy(1, 0, 0, 0, millis -> { });
    }

    public int maxAttempts() {
        return maxAttempts;
    }

    public long maxDelayMs() {
        return maxDelayMs;
    }

    public long maxRateLimitWaitMs() {
        return maxRateLimitWaitMs;
    }

    /** Retryable means network, server, rate-limit or 5xx. Conflicts are handled by the caller. */
    public static boolean isRetryable(GitHubException e) {
        return e instanceof GitHubException.Network
                || e instanceof GitHubException.Server
                || e instanceof GitHubException.RateLimit;
    }

    /**
     * Computes how long to wait before the next attempt.
     *
     * @param failedAttempt 1-based number of attempts already made
     * @param error         the failure from the last attempt
     * @param nowMs         wall clock in milliseconds since the epoch
     * @return delay in milliseconds, or -1 when the call must not be retried
     */
    public long delayForAttempt(int failedAttempt, GitHubException error, long nowMs) {
        if (failedAttempt < 1 || error == null || !isRetryable(error)) {
            return -1;
        }
        if (failedAttempt >= maxAttempts) {
            return -1;
        }
        if (error instanceof GitHubException.RateLimit) {
            GitHubException.RateLimit rl = (GitHubException.RateLimit) error;
            Long wait = null;
            if (rl.retryAfterMillis() != null) {
                wait = Math.max(0L, rl.retryAfterMillis());
            } else if (rl.rateLimitResetEpochSeconds() != null) {
                wait = Math.max(0L, rl.rateLimitResetEpochSeconds() * 1000L - nowMs);
            }
            if (wait != null) {
                return wait > maxRateLimitWaitMs ? -1 : wait;
            }
            // Rate limited without reset metadata: fall back to exponential backoff.
        }
        Long headerWait = error.retryAfterMillis();
        if (headerWait != null && error instanceof GitHubException.Server) {
            return headerWait > maxRateLimitWaitMs ? -1 : Math.max(0L, headerWait);
        }
        long delay = baseDelayMs << Math.min(failedAttempt - 1, 20);
        if (delay < 0 || delay > maxDelayMs) {
            delay = maxDelayMs;
        }
        return delay;
    }

    /** Sleeps using the injected sleeper. */
    public void sleep(long millis) throws InterruptedException {
        if (millis > 0) {
            sleeper.sleep(millis);
        }
    }

    /**
     * Parses a {@code Retry-After} header: either non-negative integer seconds
     * or an HTTP-date (RFC 1123).
     *
     * @return milliseconds to wait, or null if absent/unparseable
     */
    public static Long parseRetryAfterMillis(String header, long nowMs) {
        if (header == null) {
            return null;
        }
        String value = header.trim();
        if (value.isEmpty()) {
            return null;
        }
        try {
            long seconds = Long.parseLong(value);
            if (seconds < 0) {
                return null;
            }
            return seconds * 1000L;
        } catch (NumberFormatException ignored) {
            // Try HTTP-date below.
        }
        try {
            ZonedDateTime when = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME);
            long diff = when.toInstant().toEpochMilli() - nowMs;
            return Math.max(0L, diff);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** Parses {@code X-RateLimit-Reset} (epoch seconds), or null if absent/invalid. */
    public static Long parseRateLimitResetSeconds(String header) {
        if (header == null) {
            return null;
        }
        try {
            long value = Long.parseLong(header.trim());
            return value >= 0 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
