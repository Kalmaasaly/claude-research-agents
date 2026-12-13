package com.researchagents.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import org.springframework.http.ProblemDetail;

/**
 * A background research job, as returned by {@code /api/v1/jobs}.
 *
 * @param type             {@code research}, {@code refine}, {@code pipeline} or {@code search}
 * @param estimatedCostUsd the real cost, once the job has succeeded
 * @param result           the same body the synchronous endpoint returns, once the job has succeeded
 * @param error            the problem the synchronous endpoint would return, once the job has failed
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Job(
        String id,
        String type,
        Status status,
        String question,
        Boolean factCheck,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        Double estimatedCostUsd,
        Object result,
        ProblemDetail error) {

    public enum Status {
        QUEUED, RUNNING, SUCCEEDED, FAILED;

        public boolean finished() {
            return this == SUCCEEDED || this == FAILED;
        }
    }
}
