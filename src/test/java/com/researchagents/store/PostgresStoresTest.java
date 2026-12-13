package com.researchagents.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.researchagents.access.ApiClient;
import com.researchagents.api.dto.Job;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The PostgreSQL stores, in the whole application started with the "postgres" profile: Flyway creates the
 * tables, and each store reads back what it wrote. Needs Docker; skipped without it.
 */
@SpringBootTest(properties = "access.admin-key-sha256=69a5265506c94c77b787a7d7377b7685a0eff82e33920a71e7ee22cd6154953e")
@ActiveProfiles("postgres")
@Testcontainers(disabledWithoutDocker = true)
class PostgresStoresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private ClientStore clients;

    @Autowired
    private JobStore jobs;

    @Autowired
    private UsageLedger ledger;

    @Autowired
    private ObjectMapper json;

    @Test
    void usesThePostgresStores() {
        assertThat(clients).isInstanceOf(JdbcClientStore.class);
        assertThat(jobs).isInstanceOf(JdbcJobStore.class);
        assertThat(ledger).isInstanceOf(JdbcUsageLedger.class);
    }

    @Test
    void storesCallersAndFindsOnlyActiveOnesByKey() {
        String id = "acme-" + UUID.randomUUID().toString().substring(0, 8);
        String hash = UUID.randomUUID().toString().replace("-", "").repeat(2);
        ApiClient client = new ApiClient(id, hash, 10, 2, 5.0, true, Instant.parse("2026-12-13T10:00:00Z"));
        clients.insert(client);

        assertThat(clients.find(id)).contains(client);
        assertThat(clients.findActiveByKeySha256(hash)).contains(client);
        assertThatThrownBy(() -> clients.insert(client)).isInstanceOf(ClientStore.DuplicateException.class);

        clients.update(client.withLimits(20, 3, 7.5).withActive(false));
        assertThat(clients.find(id)).get().satisfies(stored -> {
            assertThat(stored.requestsPerMinute()).isEqualTo(20);
            assertThat(stored.dailyBudgetUsd()).isEqualTo(7.5);
            assertThat(stored.active()).isFalse();
        });
        assertThat(clients.findActiveByKeySha256(hash)).isEmpty();
        assertThat(clients.findAll()).extracting(ApiClient::id).contains(id);
    }

    @Test
    void storesAJobThroughItsLifecycleWithItsResultAsJson() throws Exception {
        String id = UUID.randomUUID().toString();
        Instant created = Instant.parse("2026-12-13T10:00:00Z");
        jobs.insert(StoredJob.queued(id, "acme-jobs", "refine", "What are passkeys?", false, created));
        jobs.markRunning(id, created.plusSeconds(1));
        JsonNode result = json.readTree("{\"answer\": \"# Report\", \"scores\": [7, 9]}");
        jobs.markSucceeded(id, created.plusSeconds(90), result, 0.42);

        StoredJob stored = jobs.find(id).orElseThrow();
        assertThat(stored.status()).isEqualTo(Job.Status.SUCCEEDED);
        assertThat(stored.factCheck()).isFalse();
        assertThat(stored.startedAt()).isEqualTo(created.plusSeconds(1));
        assertThat(stored.finishedAt()).isEqualTo(created.plusSeconds(90));
        assertThat(stored.estimatedCostUsd()).isEqualTo(0.42);
        assertThat(stored.result()).isEqualTo(result);

        assertThat(jobs.findByOwner("acme-jobs", 10)).singleElement().satisfies(summary -> {
            assertThat(summary.id()).isEqualTo(id);
            assertThat(summary.result()).isNull();
        });
        assertThat(jobs.findByOwner("someone-else", 10)).isEmpty();
    }

    @Test
    void failsUnfinishedJobsAndDeletesOldOnes() throws Exception {
        String queued = UUID.randomUUID().toString();
        String noOwner = UUID.randomUUID().toString();
        Instant created = Instant.parse("2026-01-01T10:00:00Z");
        jobs.insert(StoredJob.queued(queued, "acme-restart", "research", "q", null, created));
        jobs.insert(StoredJob.queued(noOwner, null, "search", "q", null, created));
        JsonNode error = json.readTree("{\"status\": 503, \"detail\": \"restarted\"}");

        assertThat(jobs.failUnfinished(created.plusSeconds(60), error)).isGreaterThanOrEqualTo(2);
        assertThat(jobs.find(queued).orElseThrow().error()).isEqualTo(error);
        assertThat(jobs.findByOwner(null, 50)).extracting(StoredJob::id).contains(noOwner);

        assertThat(jobs.deleteFinishedBefore(created.plusSeconds(61))).isGreaterThanOrEqualTo(2);
        assertThat(jobs.find(queued)).isEmpty();
    }

    @Test
    void sumsChargesPerCallerAndPerDay() {
        String acme = "acme-ledger-" + UUID.randomUUID().toString().substring(0, 6);
        Instant day = Instant.parse("2025-06-01T00:00:00Z");
        ledger.record(new UsageLedger.Charge(acme, "research", "job-1", 0.25, day.plusSeconds(3600)));
        ledger.record(new UsageLedger.Charge(acme, "refine", "job-2", 0.75, day.plusSeconds(7200)));
        ledger.record(new UsageLedger.Charge(acme, "search", null, 0.10, day.plusSeconds(86_400 + 60)));
        ledger.record(new UsageLedger.Charge(null, "search", null, 0.05, day.plusSeconds(60)));

        assertThat(ledger.spent(acme, day, day.plusSeconds(86_400))).isEqualTo(1.00);
        assertThat(ledger.spent(null, day, day.plusSeconds(86_400))).isEqualTo(0.05);
        assertThat(ledger.spentByAll(day, day.plusSeconds(86_400))).isEqualTo(1.05);
        assertThat(ledger.daily(LocalDate.parse("2025-06-01"), LocalDate.parse("2025-06-02")))
                .filteredOn(usage -> acme.equals(usage.clientId()))
                .containsExactly(
                        new UsageLedger.DailyUsage(LocalDate.parse("2025-06-01"), acme, 2, 1.00),
                        new UsageLedger.DailyUsage(LocalDate.parse("2025-06-02"), acme, 1, 0.10));
    }
}
