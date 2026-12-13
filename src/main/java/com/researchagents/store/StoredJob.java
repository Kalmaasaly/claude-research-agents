package com.researchagents.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.researchagents.api.dto.Job;
import java.time.Instant;

/**
 * A job as stored.
 *
 * @param owner the id of the caller that created it; {@code null} when access is disabled
 */
public record StoredJob(
        String id,
        String owner,
        String type,
        Job.Status status,
        String question,
        Boolean factCheck,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        Double estimatedCostUsd,
        JsonNode result,
        JsonNode error) {

    public static StoredJob queued(String id, String owner, String type, String question, Boolean factCheck,
            Instant createdAt) {
        return new StoredJob(id, owner, type, Job.Status.QUEUED, question, factCheck, createdAt, null, null, null,
                null, null);
    }

    public Job toJob() {
        return new Job(id, type, status, question, factCheck, createdAt, startedAt, finishedAt, estimatedCostUsd,
                result, error);
    }

    /** The same job without its result and error, as lists show it. */
    public StoredJob summary() {
        return new StoredJob(id, owner, type, status, question, factCheck, createdAt, startedAt, finishedAt,
                estimatedCostUsd, null, null);
    }
}
