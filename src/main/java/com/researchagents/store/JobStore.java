package com.researchagents.store;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Background jobs and their results. */
public interface JobStore {

    void insert(StoredJob job);

    void markRunning(String id, Instant at);

    void markSucceeded(String id, Instant at, JsonNode result, double estimatedCostUsd);

    void markFailed(String id, Instant at, JsonNode error);

    Optional<StoredJob> find(String id);

    /** The owner's most recent jobs, newest first, without results. {@code owner} may be {@code null}. */
    List<StoredJob> findByOwner(String owner, int limit);

    /** Deletes the jobs that finished before {@code cutoff}; returns how many. */
    int deleteFinishedBefore(Instant cutoff);

    /** Fails every queued or running job, after a restart; returns how many. */
    int failUnfinished(Instant at, JsonNode error);
}
