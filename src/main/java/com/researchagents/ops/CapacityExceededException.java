package com.researchagents.ops;

/** All callers together reached {@code ops.global-daily-budget-usd}. Returned as HTTP 503 with Retry-After. */
public class CapacityExceededException extends RuntimeException {

    private final long retryAfterSeconds;

    public CapacityExceededException(String message, long retryAfterSeconds) {
        super(message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
