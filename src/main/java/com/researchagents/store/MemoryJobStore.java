package com.researchagents.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.researchagents.api.dto.Job;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Jobs in memory, for local development: lost when the service stops. */
@Component
@Profile("!postgres")
public class MemoryJobStore implements JobStore {

    private final Map<String, StoredJob> jobs = new ConcurrentHashMap<>();

    @Override
    public void insert(StoredJob job) {
        jobs.put(job.id(), job);
    }

    @Override
    public void markRunning(String id, Instant at) {
        jobs.computeIfPresent(id, (key, job) -> new StoredJob(job.id(), job.owner(), job.type(), Job.Status.RUNNING,
                job.question(), job.factCheck(), job.createdAt(), at, null, null, null, null));
    }

    @Override
    public void markSucceeded(String id, Instant at, JsonNode result, double estimatedCostUsd) {
        jobs.computeIfPresent(id, (key, job) -> new StoredJob(job.id(), job.owner(), job.type(),
                Job.Status.SUCCEEDED, job.question(), job.factCheck(), job.createdAt(), job.startedAt(), at,
                estimatedCostUsd, result, null));
    }

    @Override
    public void markFailed(String id, Instant at, JsonNode error) {
        jobs.computeIfPresent(id, (key, job) -> failed(job, at, error));
    }

    @Override
    public Optional<StoredJob> find(String id) {
        return Optional.ofNullable(jobs.get(id));
    }

    @Override
    public List<StoredJob> findByOwner(String owner, int limit) {
        return jobs.values().stream()
                .filter(job -> Objects.equals(job.owner(), owner))
                .sorted(Comparator.comparing(StoredJob::createdAt).reversed())
                .limit(limit)
                .map(StoredJob::summary)
                .toList();
    }

    @Override
    public int deleteFinishedBefore(Instant cutoff) {
        int before = jobs.size();
        jobs.values().removeIf(job -> job.finishedAt() != null && job.finishedAt().isBefore(cutoff));
        return before - jobs.size();
    }

    @Override
    public int failUnfinished(Instant at, JsonNode error) {
        int count = 0;
        for (StoredJob job : jobs.values()) {
            if (!job.status().finished()) {
                jobs.put(job.id(), failed(job, at, error));
                count++;
            }
        }
        return count;
    }

    private static StoredJob failed(StoredJob job, Instant at, JsonNode error) {
        return new StoredJob(job.id(), job.owner(), job.type(), Job.Status.FAILED, job.question(), job.factCheck(),
                job.createdAt(), job.startedAt(), at, null, null, error);
    }
}
