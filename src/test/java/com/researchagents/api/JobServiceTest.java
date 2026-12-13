package com.researchagents.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.researchagents.access.ApiClient;
import com.researchagents.access.UsageLimitExceededException;
import com.researchagents.access.UsageLimiter;
import com.researchagents.agent.AgentException;
import com.researchagents.agent.IterativeResearch;
import com.researchagents.agent.ResearchCoordinator;
import com.researchagents.agent.ResearchPipeline;
import com.researchagents.agent.SearchAgent;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.Job;
import com.researchagents.api.dto.ResearchRequest;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import com.researchagents.ops.OpsAlerts;
import com.researchagents.ops.OpsProperties;
import com.researchagents.store.MemoryJobStore;
import com.researchagents.store.MemoryUsageLedger;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class JobServiceTest {

    private static final ApiClient ACME = new ApiClient("acme", "a".repeat(64), 100, 3, 10, true, Instant.EPOCH);
    private static final ApiClient OTHER = new ApiClient("other", "b".repeat(64), 100, 3, 10, true, Instant.EPOCH);
    private static final ResearchRequest QUESTION = new ResearchRequest(" passkeys ");

    /** A clock the test moves by hand. */
    private static final class ManualClock extends Clock {
        private volatile Instant now = Instant.parse("2026-12-13T10:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final ResearchCoordinator coordinator = mock(ResearchCoordinator.class);
    private final ManualClock clock = new ManualClock();
    private final OpsProperties ops = new OpsProperties(100, 80, "", Duration.ofHours(1));
    private final MemoryUsageLedger ledger = new MemoryUsageLedger();
    private final MemoryJobStore store = new MemoryJobStore();
    private final ObjectMapper json = Jackson2ObjectMapperBuilder.json().build();
    private final UsageLimiter limiter = new UsageLimiter(ledger, ops, new OpsAlerts(ops));
    private JobService service;

    private JobService service(int workers, int queueCapacity) {
        ResearchProperties properties = new ResearchProperties("claude-haiku-4-5-20251001", 16_000,
                new ResearchProperties.Pricing(1, 5, 10),
                new ResearchProperties.Search(10, 5, true),
                new ResearchProperties.Coordinator(14, 4, 4, 1.00),
                new ResearchProperties.FactCheck(true),
                new ResearchProperties.Refinement(3, 8, 3, 3.50, ""));
        ResearchTasks tasks = new ResearchTasks(coordinator, mock(IterativeResearch.class),
                mock(ResearchPipeline.class), mock(SearchAgent.class), properties);
        service = new JobService(tasks, limiter, new ApiExceptionHandler(new OpsAlerts(ops)), store,
                new JobsProperties(workers, queueCapacity, Duration.ofHours(1)), json, clock);
        return service;
    }

    @AfterEach
    void stopWorkers() {
        if (service != null) {
            service.shutdown();
        }
    }

    private static CoordinatedResult report(double costUsd) {
        return new CoordinatedResult("# Report", "report_completed", null, 4, List.of(), Usage.NONE,
                new Usage(0, 0, 0, costUsd), 1000);
    }

    private Job awaitFinished(ApiClient client, String id) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Job job = service.find(client, id).orElseThrow();
            if (job.status().finished()) {
                return job;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("job " + id + " did not finish");
    }

    @Test
    void runsTheWorkInTheBackgroundAndKeepsTheResultAndItsCost() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(coordinator.research("passkeys")).thenAnswer(invocation -> {
            release.await();
            return report(0.42);
        });
        service(1, 10);

        Job queued = service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION);
        assertThat(queued.status()).isIn(Job.Status.QUEUED, Job.Status.RUNNING);
        assertThat(queued.type()).isEqualTo("research");
        assertThat(queued.question()).isEqualTo("passkeys");
        assertThat(limiter.usage(ACME).running()).isEqualTo(1);
        assertThat(limiter.usage(ACME).reservedUsd()).isEqualTo(1.00);

        release.countDown();
        Job done = awaitFinished(ACME, queued.id());
        assertThat(done.status()).isEqualTo(Job.Status.SUCCEEDED);
        assertThat(done.result()).isEqualTo(json.valueToTree(report(0.42)));
        assertThat(done.estimatedCostUsd()).isEqualTo(0.42);
        assertThat(done.startedAt()).isNotNull();
        assertThat(done.finishedAt()).isNotNull();
        assertThat(done.error()).isNull();

        UsageLimiter.Snapshot usage = limiter.usage(ACME);
        assertThat(usage.running()).isZero();
        assertThat(usage.reservedUsd()).isZero();
        assertThat(usage.spentUsd()).isEqualTo(0.42);
    }

    @Test
    void aFailedJobKeepsTheProblemTheSynchronousEndpointWouldReturnAndIsNotCharged() throws Exception {
        when(coordinator.research(anyString())).thenThrow(new AgentException("The report agent returned no text"));
        service(1, 10);

        Job done = awaitFinished(ACME, service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION).id());

        assertThat(done.status()).isEqualTo(Job.Status.FAILED);
        assertThat(done.error().get("status").asInt()).isEqualTo(502);
        assertThat(done.error().get("detail").asText()).isEqualTo(ApiExceptionHandler.RESEARCH_FAILED);
        assertThat(done.error().get("errorId").asText()).matches("[0-9a-f]{8}");
        assertThat(done.result()).isNull();
        assertThat(limiter.usage(ACME).spentUsd()).isZero();
        assertThat(limiter.usage(ACME).running()).isZero();
    }

    @Test
    void anUnexpectedErrorIsReportedWithoutItsDetails() throws Exception {
        when(coordinator.research(anyString())).thenThrow(new IllegalStateException("secret internal state"));
        service(1, 10);

        Job done = awaitFinished(ACME, service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION).id());

        assertThat(done.error().get("status").asInt()).isEqualTo(500);
        assertThat(done.error().get("detail").asText()).isEqualTo("The job failed unexpectedly.");
        assertThat(done.error().toString()).doesNotContain("secret");
    }

    @Test
    void aCallerSeesOnlyItsOwnJobsAndTheListHasNoResults() throws Exception {
        when(coordinator.research(anyString())).thenReturn(report(0.10));
        service(2, 10);
        Job first = service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION);
        awaitFinished(ACME, first.id());
        clock.advance(Duration.ofSeconds(1));
        Job second = service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION);
        awaitFinished(ACME, second.id());
        service.submit(OTHER, ResearchTasks.Type.RESEARCH, QUESTION);

        assertThat(service.find(OTHER, first.id())).isEmpty();
        assertThat(service.find(ACME, "no-such-job")).isEmpty();
        assertThat(service.list(ACME)).extracting(Job::id).containsExactly(second.id(), first.id());
        assertThat(service.list(ACME)).allSatisfy(job -> assertThat(job.result()).isNull());
        assertThat(service.list(OTHER)).hasSize(1);
    }

    @Test
    void queuedJobsCountTowardTheCallersConcurrentLimit() {
        CountDownLatch release = new CountDownLatch(1);
        when(coordinator.research(anyString())).thenAnswer(invocation -> {
            release.await();
            return report(0.10);
        });
        service(1, 10);
        try {
            for (int i = 0; i < 3; i++) {
                service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION);
            }
            assertThatThrownBy(() -> service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION))
                    .isInstanceOf(UsageLimitExceededException.class)
                    .hasMessageContaining("limit is 3");
        } finally {
            release.countDown();
        }
    }

    @Test
    void aFullQueueRejectsTheJobAndReleasesItsReservation() {
        CountDownLatch release = new CountDownLatch(1);
        when(coordinator.research(anyString())).thenAnswer(invocation -> {
            release.await();
            return report(0.10);
        });
        service(1, 1);
        try {
            service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION); // running
            service.submit(OTHER, ResearchTasks.Type.RESEARCH, QUESTION); // waiting
            awaitRunning();

            assertThatThrownBy(() -> service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION))
                    .isInstanceOf(JobQueueFullException.class);
            assertThat(limiter.usage(ACME).running()).isEqualTo(1);
            assertThat(limiter.usage(ACME).reservedUsd()).isEqualTo(1.00);
            assertThat(service.list(ACME)).hasSize(1);
        } finally {
            release.countDown();
        }
    }

    private void awaitRunning() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (service.list(ACME).getFirst().status() != Job.Status.RUNNING) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("job did not start");
            }
            Thread.onSpinWait();
        }
    }

    @Test
    void forgetsFinishedJobsAfterTheRetention() throws Exception {
        when(coordinator.research(anyString())).thenReturn(report(0.10));
        service(1, 10);
        Job job = service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION);
        awaitFinished(ACME, job.id());

        clock.advance(Duration.ofMinutes(59));
        service.purge();
        assertThat(service.find(ACME, job.id())).isPresent();

        clock.advance(Duration.ofMinutes(2));
        service.purge();
        assertThat(service.find(ACME, job.id())).isEmpty();
    }

    @Test
    void withoutAccessControlJobsHaveNoOwnerAndNoLimits() throws Exception {
        when(coordinator.research(anyString())).thenReturn(report(0.10));
        service(1, 10);

        Job job = service.submit(null, ResearchTasks.Type.RESEARCH, QUESTION);

        assertThat(awaitFinished(null, job.id()).status()).isEqualTo(Job.Status.SUCCEEDED);
    }

    @Test
    void chargesTheJobToTheCallerWithItsIdAsReference() throws Exception {
        when(coordinator.research(anyString())).thenReturn(report(0.42));
        service(1, 10);
        Job job = service.submit(ACME, ResearchTasks.Type.RESEARCH, QUESTION);
        awaitFinished(ACME, job.id());

        assertThat(limiter.usage(ACME).spentUsd()).isEqualTo(0.42);
        assertThat(ledger.daily(java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                java.time.LocalDate.now(java.time.ZoneOffset.UTC)))
                .singleElement().satisfies(usage -> assertThat(usage.clientId()).isEqualTo("acme"));
    }

    @Test
    void jobsLeftUnfinishedByAPreviousRunAreMarkedFailedAtStartup() {
        store.insert(com.researchagents.store.StoredJob.queued("old-queued", "acme", "research", "q", null,
                Instant.parse("2026-12-13T09:00:00Z")));
        store.insert(com.researchagents.store.StoredJob.queued("old-running", "acme", "refine", "q", null,
                Instant.parse("2026-12-13T09:00:00Z")));
        store.markRunning("old-running", Instant.parse("2026-12-13T09:00:01Z"));
        service(1, 10);

        service.failInterruptedJobs();

        for (String id : List.of("old-queued", "old-running")) {
            Job job = service.find(ACME, id).orElseThrow();
            assertThat(job.status()).isEqualTo(Job.Status.FAILED);
            assertThat(job.error().get("status").asInt()).isEqualTo(503);
            assertThat(job.error().get("detail").asText()).isEqualTo(JobService.RESTARTED);
        }
    }
}
