package com.researchagents.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.researchagents.ops.CapacityExceededException;
import com.researchagents.ops.OpsAlerts;
import com.researchagents.ops.OpsProperties;
import com.researchagents.store.MemoryUsageLedger;
import com.researchagents.store.UsageLedger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class UsageLimiterTest {

    /** A clock the test moves by hand. */
    static final class ManualClock extends Clock {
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

    /** Records alerts instead of sending them. */
    private static final class RecordingAlerts extends OpsAlerts {
        final List<String> keys = new ArrayList<>();

        RecordingAlerts(OpsProperties properties) {
            super(properties);
        }

        @Override
        public boolean alert(String key, String message) {
            keys.add(key);
            return true;
        }
    }

    private final ManualClock clock = new ManualClock();
    private final MemoryUsageLedger ledger = new MemoryUsageLedger();
    private final OpsProperties ops = new OpsProperties(20.00, 80, "", Duration.ofHours(1));
    private final RecordingAlerts alerts = new RecordingAlerts(ops);
    private final UsageLimiter limiter = new UsageLimiter(ledger, ops, alerts, clock);

    private static ApiClient client(int perMinute, int concurrent, double dailyUsd) {
        return new ApiClient("acme", "a".repeat(64), perMinute, concurrent, dailyUsd, true, Instant.EPOCH);
    }

    private void run(ApiClient client, double reserveUsd, double costUsd) {
        try (UsageLimiter.Permit permit = limiter.acquire(client, reserveUsd, "research")) {
            permit.charge(costUsd);
        }
    }

    @Test
    void rejectsRequestsOverThePerMinuteLimitUntilTheWindowMoves() {
        ApiClient client = client(2, 5, 100);
        run(client, 1, 0.1);
        clock.advance(Duration.ofSeconds(20));
        run(client, 1, 0.1);

        assertThatThrownBy(() -> limiter.acquire(client, 1, "research"))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("2 requests per minute")
                .extracting(e -> ((UsageLimitExceededException) e).retryAfterSeconds())
                .isEqualTo(41L);

        clock.advance(Duration.ofSeconds(40));
        run(client, 1, 0.1);
    }

    @Test
    void rejectsMoreConcurrentRequestsThanAllowedAndFreesTheSlotWhenOneEnds() {
        ApiClient client = client(100, 2, 100);
        UsageLimiter.Permit first = limiter.acquire(client, 1, "research");
        UsageLimiter.Permit second = limiter.acquire(client, 1, "research");

        assertThatThrownBy(() -> limiter.acquire(client, 1, "research"))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("limit is 2");

        first.close();
        first.close(); // closing twice frees only one slot
        limiter.acquire(client, 1, "research").close();
        assertThat(limiter.usage(client).running()).isEqualTo(1);
        second.close();
        assertThat(limiter.usage(client).running()).isZero();
    }

    @Test
    void reservesTheMostARequestCanCostSoParallelRequestsCannotPassTheBudgetTogether() {
        ApiClient client = client(100, 5, 5.00);
        UsageLimiter.Permit refine = limiter.acquire(client, 3.50, "refine");

        assertThatThrownBy(() -> limiter.acquire(client, 3.50, "refine"))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("Daily budget reached: $1.50 of $5.00 is left");
        limiter.acquire(client, 1.00, "research").close(); // a smaller request still fits

        refine.charge(0.80);
        refine.close();
        UsageLimiter.Snapshot usage = limiter.usage(client);
        assertThat(usage.spentUsd()).isEqualTo(0.80);
        assertThat(usage.reservedUsd()).isZero();
        limiter.acquire(client, 3.50, "refine").close(); // 0.80 spent + 3.50 fits in 5.00
    }

    @Test
    void recordsEachChargedRequestInTheLedgerWithItsKindAndJob() {
        ApiClient client = client(100, 5, 5.00);
        try (UsageLimiter.Permit permit = limiter.acquire(client, 3.50, "refine")) {
            permit.reference("job-1");
            permit.charge(0.80);
        }

        assertThat(ledger.daily(LocalDate.parse("2026-12-13"), LocalDate.parse("2026-12-13")))
                .containsExactly(new UsageLedger.DailyUsage(LocalDate.parse("2026-12-13"), "acme", 1, 0.80));
    }

    @Test
    void theDailyBudgetIsReadFromTheLedgerSoItSurvivesARestart() {
        ApiClient client = client(100, 5, 1.00);
        run(client, 1.00, 0.70);

        UsageLimiter restarted = new UsageLimiter(ledger, ops, alerts, clock);
        assertThatThrownBy(() -> restarted.acquire(client, 1.00, "research"))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("$0.30 of $1.00 is left")
                .extracting(e -> ((UsageLimitExceededException) e).retryAfterSeconds())
                .isEqualTo(Duration.ofHours(14).toSeconds()); // until midnight UTC
    }

    @Test
    void startsANewBudgetAtMidnightUtc() {
        ApiClient client = client(100, 5, 1.00);
        run(client, 1.00, 1.00);
        assertThatThrownBy(() -> limiter.acquire(client, 1.00, "research"))
                .isInstanceOf(UsageLimitExceededException.class);

        clock.advance(Duration.ofHours(14));
        run(client, 1.00, 0.20);
        assertThat(limiter.usage(client).spentUsd()).isEqualTo(0.20);
    }

    @Test
    void aRequestThatFailsBeforeItIsChargedCostsNothingAndIsNotRecorded() {
        ApiClient client = client(100, 5, 1.00);
        try (UsageLimiter.Permit permit = limiter.acquire(client, 1.00, "research")) {
            assertThat(permit).isNotNull();
        }
        assertThat(limiter.usage(client).spentUsd()).isZero();
        assertThat(ledger.daily(LocalDate.parse("2026-12-13"), LocalDate.parse("2026-12-13"))).isEmpty();
    }

    @Test
    void spendingOfAFailedRequestCountsForEveryoneButNotForTheCaller() {
        ApiClient client = client(100, 5, 100);
        try (UsageLimiter.Permit permit = limiter.acquire(client, 1.00, "research")) {
            permit.absorb(17.00);
        }

        assertThat(limiter.usage(client).spentUsd()).isZero();
        assertThat(ledger.daily(LocalDate.parse("2026-12-13"), LocalDate.parse("2026-12-13")))
                .containsExactly(new UsageLedger.DailyUsage(LocalDate.parse("2026-12-13"), null, 1, 17.00));
        assertThat(alerts.keys).containsExactly("spend-2026-12-13"); // 17.00 of 20.00: past 80%
        assertThatThrownBy(() -> limiter.acquire(client, 3.50, "refine"))
                .isInstanceOf(CapacityExceededException.class);
    }

    @Test
    void refusesARequestThatCanCostMoreThanTheWholeDailyBudgetWithoutARetryTime() {
        ApiClient client = client(100, 5, 2.00);

        assertThatThrownBy(() -> limiter.acquire(client, 3.50, "refine"))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("more than the daily budget of $2.00")
                .extracting(e -> ((UsageLimitExceededException) e).retryAfterSeconds())
                .isEqualTo(-1L);
    }

    @Test
    void callersHaveSeparateLimits() {
        ApiClient acme = client(1, 5, 100);
        ApiClient other = new ApiClient("other", "b".repeat(64), 1, 5, 100, true, Instant.EPOCH);
        run(acme, 1, 0);

        run(other, 1, 0);
        assertThatThrownBy(() -> limiter.acquire(acme, 1, "research"))
                .isInstanceOf(UsageLimitExceededException.class);
    }

    @Test
    void theGlobalDailyBudgetStopsEveryoneAndAlertsTheOperator() {
        ApiClient acme = client(100, 5, 100);
        ApiClient other = new ApiClient("other", "b".repeat(64), 100, 5, 100, true, Instant.EPOCH);
        run(acme, 10, 9.00);
        run(other, 10, 9.00); // 18.00 of 20.00 spent: past 80%
        assertThat(alerts.keys).containsExactly("spend-2026-12-13");

        assertThatThrownBy(() -> limiter.acquire(other, 3.50, "refine"))
                .isInstanceOf(CapacityExceededException.class)
                .hasMessageContaining("capacity for today")
                .extracting(e -> ((CapacityExceededException) e).retryAfterSeconds())
                .isEqualTo(Duration.ofHours(14).toSeconds());
        assertThat(alerts.keys).contains("global-budget-2026-12-13");
        limiter.acquire(other, 1.00, "research").close(); // a cheaper request still fits
    }

    @Test
    void withoutACallerOnlyTheGlobalBudgetApplies() {
        for (int i = 0; i < 100; i++) {
            limiter.acquire(null, 10, "research").close();
        }
        run(null, 10, 15.00);

        assertThatThrownBy(() -> limiter.acquire(null, 10, "research"))
                .isInstanceOf(CapacityExceededException.class);
        assertThat(ledger.spentByAll(Instant.parse("2026-12-13T00:00:00Z"), Instant.parse("2026-12-14T00:00:00Z")))
                .isEqualTo(15.00);
    }
}
