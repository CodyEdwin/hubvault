package com.codyedwin.hubvault.core.github;

/**
 * Typed GitHub failure hierarchy. Every subclass maps one failure domain so
 * the UI can give actionable guidance (bad token, missing scope, not found,
 * rate limit, ref conflict, server error, network error).
 */
public class GitHubException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Code {
        AUTH, FORBIDDEN, NOT_FOUND, RATE_LIMIT, CONFLICT, SERVER, NETWORK,
        INVALID_RESPONSE, API, CANCELLED
    }

    private final Code code;
    private final int statusCode;
    private final Long retryAfterMillis;
    private final Long rateLimitResetEpochSeconds;

    protected GitHubException(Code code, int statusCode, String message, Throwable cause,
                              Long retryAfterMillis, Long rateLimitResetEpochSeconds) {
        super(message, cause);
        this.code = code;
        this.statusCode = statusCode;
        this.retryAfterMillis = retryAfterMillis;
        this.rateLimitResetEpochSeconds = rateLimitResetEpochSeconds;
    }

    public Code code() {
        return code;
    }

    /** HTTP status, or 0 for transport/parse failures. */
    public int statusCode() {
        return statusCode;
    }

    public Long retryAfterMillis() {
        return retryAfterMillis;
    }

    public Long rateLimitResetEpochSeconds() {
        return rateLimitResetEpochSeconds;
    }

    /** 401: token missing, invalid or expired. */
    public static final class Auth extends GitHubException {
        private static final long serialVersionUID = 1L;

        public Auth(String message) {
            super(Code.AUTH, 401, message, null, null, null);
        }
    }

    /** 403 without rate-limit indicators: missing scope or no push permission. */
    public static final class Forbidden extends GitHubException {
        private static final long serialVersionUID = 1L;

        public Forbidden(String message) {
            super(Code.FORBIDDEN, 403, message, null, null, null);
        }
    }

    /** 404: repository, ref, commit, tree or blob does not exist (or no access). */
    public static final class NotFound extends GitHubException {
        private static final long serialVersionUID = 1L;

        public NotFound(String message) {
            super(Code.NOT_FOUND, 404, message, null, null, null);
        }
    }

    /** 403/429 with rate-limit indicators. */
    public static final class RateLimit extends GitHubException {
        private static final long serialVersionUID = 1L;

        public RateLimit(String message, int statusCode, Long retryAfterMillis,
                         Long rateLimitResetEpochSeconds) {
            super(Code.RATE_LIMIT, statusCode, message, null, retryAfterMillis,
                    rateLimitResetEpochSeconds);
        }
    }

    /** 409/422: ref update is not a fast-forward, or a concurrent create raced. */
    public static final class Conflict extends GitHubException {
        private static final long serialVersionUID = 1L;

        public Conflict(String message, int statusCode) {
            super(Code.CONFLICT, statusCode, message, null, null, null);
        }
    }

    /** 5xx from GitHub. */
    public static final class Server extends GitHubException {
        private static final long serialVersionUID = 1L;

        public Server(String message, int statusCode, Long retryAfterMillis) {
            super(Code.SERVER, statusCode, message, null, retryAfterMillis, null);
        }
    }

    /** Transport failure (no HTTP response) or interrupted retry wait. */
    public static final class Network extends GitHubException {
        private static final long serialVersionUID = 1L;

        public Network(String message, Throwable cause) {
            super(Code.NETWORK, 0, message, cause, null, null);
        }
    }

    /** Unexpected status or malformed GitHub response body. */
    public static final class InvalidResponse extends GitHubException {
        private static final long serialVersionUID = 1L;

        public InvalidResponse(String message, int statusCode, Throwable cause) {
            super(Code.INVALID_RESPONSE, statusCode, message, cause, null, null);
        }
    }

    /** Other 4xx API error with GitHub's message. */
    public static final class Api extends GitHubException {
        private static final long serialVersionUID = 1L;

        public Api(String message, int statusCode) {
            super(Code.API, statusCode, message, null, null, null);
        }
    }

    /** Retry wait interrupted / transfer cancelled. */
    public static final class Cancelled extends GitHubException {
        private static final long serialVersionUID = 1L;

        public Cancelled(String message) {
            super(Code.CANCELLED, 0, message, null, null, null);
        }
    }
}
