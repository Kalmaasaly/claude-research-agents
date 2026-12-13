package com.researchagents.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.researchagents.access.ApiClient;
import com.researchagents.access.UsageLimiter;
import com.researchagents.api.dto.Job;
import com.researchagents.api.dto.ResearchRequest;
import com.researchagents.store.JobStore;
import com.researchagents.store.StoredJob;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs research in the background and keeps each job and its result in the {@link JobStore}. A job is accepted
 * only within the caller's limits: its permit is taken when it is submitted and released when it finishes, so
 * queued and running jobs both count toward {@code max-concurrent} and reserve their cost against the budgets.
 *
 * <p>A job that was queued or running when the service stopped is marked failed when it starts again.
 */
@Component
public class JobService {

    static final String RESTARTED = "The service restarted before the job finished. Submit it again.";

    private static final Logger log = LoggerFactory.getLogger(JobService.class);
    private static final int LIST_LIMIT = 50;

    private final ResearchTasks tasks;
    private final UsageLimiter limiter;
    private final ApiExceptionHandler problems;
    private final JobStore store;
    private final JobsProperties properties;
    private final ObjectMapper json;
    private final Clock clock;
    private final ThreadPoolExecutor executor;

    @Autowired
    public JobService(ResearchTasks tasks, UsageLimiter limiter, ApiExceptionHandler problems, JobStore store,
            JobsProperties properties, ObjectMapper json) {
        this(tasks, limiter, problems, store, properties, json, Clock.systemUTC());
    }

    JobService(ResearchTasks tasks, UsageLimiter limiter, ApiExceptionHandler problems, JobStore store,
            JobsProperties properties, ObjectMapper json, Clock clock) {
        this.tasks = tasks;
        this.limiter = limiter;
        this.problems = problems;
        this.store = store;
        this.properties = properties;
        this.json = json;
        this.clock = clock;
        AtomicInteger threads = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(properties.workers(), properties.workers(), 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(properties.queueCapacity()), runnable -> {
                    Thread thread = new Thread(runnable, "research-job-" + threads.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
    }

    /** Fails the jobs a previous run of the service left queued or running: their work is gone. */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedJobs() {
        int failed = store.failUnfinished(clock.instant(),
                json.valueToTree(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, RESTARTED)));
        if (failed > 0) {
            log.warn("{} jobs were queued or running when the service stopped; they are marked failed", failed);
        }
    }

    /**
     * Queues the work and returns the job at once.
     *
     * @throws com.researchagents.access.UsageLimitExceededException if the caller is over a limit
     * @throws com.researchagents.ops.CapacityExceededException       if the global daily budget is reached
     * @throws JobQueueFullException                                   if no job can wait for a worker
     */
    public Job submit(ApiClient client, ResearchTasks.Type type, ResearchRequest request) {
        ResearchTasks.Task<?> task = tasks.task(type, request);
        if (executor.getQueue().remainingCapacity() == 0) {
            throw new JobQueueFullException("Too many jobs are waiting. Try again shortly.");
        }
        UsageLimiter.Permit permit = limiter.acquire(client, task.reserveUsd(), type.kind());
        StoredJob job = StoredJob.queued(UUID.randomUUID().toString(), owner(client), type.kind(),
                request.normalizedQuestion(), request.factCheck(), clock.instant());
        permit.reference(job.id());
        try {
            store.insert(job);
            executor.execute(() -> run(job.id(), task, permit));
        } catch (RejectedExecutionException e) {
            store.markFailed(job.id(), clock.instant(), json.valueToTree(ProblemDetail.forStatusAndDetail(
                    HttpStatus.SERVICE_UNAVAILABLE, "The job queue was full.")));
            permit.close();
            throw new JobQueueFullException("Too many jobs are waiting. Try again shortly.");
        } catch (RuntimeException e) {
            permit.close();
            throw e;
        }
        log.info("Job {} ({}) queued for {}", job.id(), job.type(), job.owner());
        return job.toJob();
    }

    /** The caller's job with this id, with its result or error once it has finished. */
    public Optional<Job> find(ApiClient client, String id) {
        return store.find(id).filter(job -> Objects.equals(job.owner(), owner(client))).map(StoredJob::toJob);
    }

    /** The caller's most recent jobs, newest first, without results. */
    public List<Job> list(ApiClient client) {
        return store.findByOwner(owner(client), LIST_LIMIT).stream().map(StoredJob::toJob).toList();
    }

    /** Deletes finished jobs older than {@code jobs.retention}. */
    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
    public void purge() {
        int deleted = store.deleteFinishedBefore(clock.instant().minus(properties.retention()));
        if (deleted > 0) {
            log.info("Deleted {} jobs older than {}", deleted, properties.retention());
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    private <T> void run(String id, ResearchTasks.Task<T> task, UsageLimiter.Permit permit) {
        T result;
        try {
            store.markRunning(id, clock.instant());
            result = task.runAndCharge(permit);
        } catch (Exception e) {
            permit.close();
            ProblemDetail problem = executor.isShutdown()
                    ? ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, RESTARTED)
                    : problems.describe(e);
            fail(id, problem);
            log.warn("Job {} failed: {}", id, e.getMessage());
            return;
        }
        // The cost is recorded before the job shows as finished, so a caller who sees SUCCEEDED sees it spent.
        permit.close();
        try {
            store.markSucceeded(id, clock.instant(), json.valueToTree(result), task.costUsd(result));
            log.info("Job {} succeeded", id);
        } catch (RuntimeException e) {
            log.error("Could not store the result of job {}", id, e);
            fail(id, problems.describe(e));
        }
    }

    private void fail(String id, ProblemDetail problem) {
        try {
            store.markFailed(id, clock.instant(), json.valueToTree(problem));
        } catch (RuntimeException storeFailure) {
            log.error("Could not record the failure of job {}", id, storeFailure);
        }
    }

    private static String owner(ApiClient client) {
        return client == null ? null : client.id();
    }
}
