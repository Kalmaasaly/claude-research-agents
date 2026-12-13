package com.researchagents.access;

/**
 * A client reached one of its limits. Returned as HTTP 429.
 *
 * @see UsageLimiter
 */
public class UsageLimitExceededException extends RuntimeException {

    private final long retryAfterSeconds;

    /** @param retryAfterSeconds when the request can succeed again; negative if waiting will not help */
    public UsageLimitExceededException(String message, long retryAfterSeconds) {
        super(message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
