package com.researchagents.api;

import com.researchagents.access.AccessProperties;
import com.researchagents.access.UsageLimiter;
import com.researchagents.api.dto.Job;
import com.researchagents.api.dto.ResearchRequest;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs research in the background. A job is accepted only within the caller's limits: its permit is taken when
 * it is submitted and released when it finishes, so queued and running jobs both count toward
 * {@code max-concurrent} and reserve their cost against the daily budget.
 *
 * <p>Jobs are kept in memory: a restart loses queued, running and finished jobs.
 */
@Component
public class JobService {

    private static final Logger log = LoggerFactory.getLogger(JobService.class);
    private static final int LIST_LIMIT = 50;

    private final ResearchTasks tasks;
    private final UsageLimiter limiter;
    private final ApiExceptionHandler problems;
    private final JobsProperties properties;
    private final Clock clock;
    private final ThreadPoolExecutor executor;
    private final Map<String, Entry> jobs = new ConcurrentHashMap<>();

    @Autowired
    public JobService(ResearchTasks tasks, UsageLimiter limiter, ApiExceptionHandler problems,
            JobsProperties properties) {
        this(tasks, limiter, problems, properties, Clock.systemUTC());
    }

    JobService(ResearchTasks tasks, UsageLimiter limiter, ApiExceptionHandler problems, JobsProperties properties,
            Clock clock) {
        this.tasks = tasks;
        this.limiter = limiter;
        this.problems = problems;
        this.properties = properties;
        this.clock = clock;
        AtomicInteger threads = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(properties.workers(), properties.workers(), 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(properties.queueCapacity()), runnable -> {
                    Thread thread = new Thread(runnable, "research-job-" + threads.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
    }

    /**
     * Queues the work and returns the job at once.
     *
     * @throws com.researchagents.access.UsageLimitExceededException if the caller is over a limit
     * @throws JobQueueFullException                                   if no job can wait for a worker
     */
    public Job submit(AccessProperties.Client client, ResearchTasks.Type type, ResearchRequest request) {
        ResearchTasks.Task<?> task = tasks.task(type, request);
        UsageLimiter.Permit permit = limiter.acquire(client, task.reserveUsd());
        Entry entry = new Entry(UUID.randomUUID().toString(), owner(client), type, request.normalizedQuestion(),
                request.factCheck(), clock.instant());
        jobs.put(entry.id, entry);
        try {
            executor.execute(() -> run(entry, task, permit));
        } catch (RejectedExecutionException e) {
            jobs.remove(entry.id);
            permit.close();
            throw new JobQueueFullException("Too many jobs are waiting. Try again shortly.");
        }
        log.info("Job {} ({}) queued for {}", entry.id, entry.type(), entry.owner);
        return entry.view(true);
    }

    /** The caller's job with this id, with its result or error once it has finished. */
    public Optional<Job> find(AccessProperties.Client client, String id) {
        Entry entry = jobs.get(id);
        return entry == null || !entry.owner.equals(owner(client)) ? Optional.empty() : Optional.of(entry.view(true));
    }

    /** The caller's most recent jobs, newest first, without results. */
    public List<Job> list(AccessProperties.Client client) {
        String owner = owner(client);
        return jobs.values().stream()
                .filter(entry -> entry.owner.equals(owner))
                .sorted(Comparator.comparing((Entry entry) -> entry.createdAt).reversed())
                .limit(LIST_LIMIT)
                .map(entry -> entry.view(false))
                .toList();
    }

    /** Forgets finished jobs older than {@code jobs.retention}. */
    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
    public void purge() {
        Instant cutoff = clock.instant().minus(properties.retention());
        jobs.values().removeIf(entry -> entry.finishedBefore(cutoff));
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    private <T> void run(Entry entry, ResearchTasks.Task<T> task, UsageLimiter.Permit permit) {
        entry.start(clock.instant());
        try (permit) {
            T result = task.runAndCharge(permit);
            entry.succeed(clock.instant(), result, task.costUsd(result));
            log.info("Job {} succeeded", entry.id);
        } catch (Exception e) {
            if (executor.isShutdown()) {
                entry.fail(clock.instant(), ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                        "The service stopped before the job finished. Submit it again."));
                log.warn("Job {} stopped by shutdown", entry.id);
                return;
            }
            entry.fail(clock.instant(), problems.describe(e));
            log.warn("Job {} failed: {}", entry.id, e.getMessage());
        }
    }

    private static String owner(AccessProperties.Client client) {
        return client == null ? "" : client.id();
    }

    /** A job's state, changed by its worker and read by the API. */
    private static final class Entry {
        private final String id;
        private final String owner;
        private final ResearchTasks.Type type;
        private final String question;
        private final Boolean factCheck;
        private final Instant createdAt;
        private Job.Status status = Job.Status.QUEUED;
        private Instant startedAt;
        private Instant finishedAt;
        private Double costUsd;
        private Object result;
        private ProblemDetail error;

        Entry(String id, String owner, ResearchTasks.Type type, String question, Boolean factCheck,
                Instant createdAt) {
            this.id = id;
            this.owner = owner;
            this.type = type;
            this.question = question;
            this.factCheck = factCheck;
            this.createdAt = createdAt;
        }

        String type() {
            return type.name().toLowerCase(Locale.ROOT);
        }

        synchronized void start(Instant now) {
            status = Job.Status.RUNNING;
            startedAt = now;
        }

        synchronized void succeed(Instant now, Object result, Double costUsd) {
            status = Job.Status.SUCCEEDED;
            finishedAt = now;
            this.result = result;
            this.costUsd = costUsd;
        }

        synchronized void fail(Instant now, ProblemDetail error) {
            status = Job.Status.FAILED;
            finishedAt = now;
            this.error = error;
        }

        synchronized boolean finishedBefore(Instant cutoff) {
            return finishedAt != null && finishedAt.isBefore(cutoff);
        }

        synchronized Job view(boolean withOutcome) {
            return new Job(id, type(), status, question, factCheck, createdAt, startedAt, finishedAt, costUsd,
                    withOutcome ? result : null, withOutcome ? error : null);
        }
    }
}
