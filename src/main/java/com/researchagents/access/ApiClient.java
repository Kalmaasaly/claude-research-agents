package com.researchagents.access;

import java.time.Instant;

/**
 * A caller of the API and its limits. The key itself is never stored, only its SHA-256 hash.
 *
 * @param id                a name for the caller, used in logs, usage records and {@code GET /api/v1/usage}
 * @param keySha256         SHA-256 of the caller's API key, 64 lowercase hex characters
 * @param requestsPerMinute requests accepted in any 60 seconds
 * @param maxConcurrent     requests and jobs queued or running at the same time
 * @param dailyBudgetUsd    estimated spending allowed per UTC day. Before a request starts, the most it can
 *                          cost is reserved against this budget; when it ends, its real cost is charged.
 * @param active            a revoked caller is inactive: its key is refused
 */
public record ApiClient(
        String id,
        String keySha256,
        int requestsPerMinute,
        int maxConcurrent,
        double dailyBudgetUsd,
        boolean active,
        Instant createdAt) {

    public ApiClient withLimits(int requestsPerMinute, int maxConcurrent, double dailyBudgetUsd) {
        return new ApiClient(id, keySha256, requestsPerMinute, maxConcurrent, dailyBudgetUsd, active, createdAt);
    }

    public ApiClient withKeySha256(String keySha256) {
        return new ApiClient(id, keySha256, requestsPerMinute, maxConcurrent, dailyBudgetUsd, active, createdAt);
    }

    public ApiClient withActive(boolean active) {
        return new ApiClient(id, keySha256, requestsPerMinute, maxConcurrent, dailyBudgetUsd, active, createdAt);
    }
}
