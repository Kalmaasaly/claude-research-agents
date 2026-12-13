package com.researchagents.api;

/** The job queue is full. Returned as HTTP 503 with {@code Retry-After}. */
public class JobQueueFullException extends RuntimeException {

    static final long RETRY_AFTER_SECONDS = 30;

    public JobQueueFullException(String message) {
        super(message);
    }
}
