package com.researchagents.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class UsageLimiterTest {

    private static final String HASH = "a".repeat(64);

    /** A clock the test moves by hand. */
    private static final class ManualClock extends Clock {
        private Instant now = Instant.parse("2026-12-13T10:00:00Z");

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

    private final ManualClock clock = new ManualClock();
    private final UsageLimiter limiter = new UsageLimiter(clock);

    private static AccessProperties.Client client(int perMinute, int concurrent, double dailyUsd) {
        return new AccessProperties.Client("acme", HASH, perMinute, concurrent, dailyUsd);
    }

    private void run(AccessProperties.Client client, double reserveUsd, double costUsd) {
        try (UsageLimiter.Permit permit = limiter.acquire(client, reserveUsd)) {
            permit.charge(costUsd);
        }
    }

    @Test
    void rejectsRequestsOverThePerMinuteLimitUntilTheWindowMoves() {
        AccessProperties.Client client = client(2, 5, 100);
        run(client, 1, 0.1);
        clock.advance(Duration.ofSeconds(20));
        run(client, 1, 0.1);

        assertThatThrownBy(() -> limiter.acquire(client, 1))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("2 requests per minute")
                .extracting(e -> ((UsageLimitExceededException) e).retryAfterSeconds())
                .isEqualTo(41L);

        clock.advance(Duration.ofSeconds(40));
        run(client, 1, 0.1);
    }

    @Test
    void rejectsMoreConcurrentRequestsThanAllowedAndFreesTheSlotWhenOneEnds() {
        AccessProperties.Client client = client(100, 2, 100);
        UsageLimiter.Permit first = limiter.acquire(client, 1);
        UsageLimiter.Permit second = limiter.acquire(client, 1);

        assertThatThrownBy(() -> limiter.acquire(client, 1))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("limit is 2");

        first.close();
        first.close(); // closing twice frees only one slot
        limiter.acquire(client, 1).close();
        assertThat(limiter.usage(client).running()).isEqualTo(1);
        second.close();
        assertThat(limiter.usage(client).running()).isZero();
    }

    @Test
    void reservesTheMostARequestCanCostSoParallelRequestsCannotPassTheBudgetTogether() {
        AccessProperties.Client client = client(100, 5, 5.00);
        UsageLimiter.Permit refine = limiter.acquire(client, 3.50);

        assertThatThrownBy(() -> limiter.acquire(client, 3.50))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("Daily budget reached: $1.50 of $5.00 is left");
        limiter.acquire(client, 1.00).close(); // a smaller request still fits

        refine.charge(0.80);
        refine.close();
        UsageLimiter.Snapshot usage = limiter.usage(client);
        assertThat(usage.spentUsd()).isEqualTo(0.80);
        assertThat(usage.reservedUsd()).isZero();
        limiter.acquire(client, 3.50).close(); // 0.80 spent + 3.50 fits in 5.00
    }

    @Test
    void chargesTheRealCostAndBlocksTheDayOnceTheBudgetIsSpent() {
        AccessProperties.Client client = client(100, 5, 1.00);
        run(client, 1.00, 0.70);

        assertThatThrownBy(() -> limiter.acquire(client, 1.00))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("$0.30 of $1.00 is left")
                .extracting(e -> ((UsageLimitExceededException) e).retryAfterSeconds())
                .isEqualTo(Duration.ofHours(14).toSeconds()); // until midnight UTC
    }

    @Test
    void startsANewBudgetAtMidnightUtc() {
        AccessProperties.Client client = client(100, 5, 1.00);
        run(client, 1.00, 1.00);
        assertThatThrownBy(() -> limiter.acquire(client, 1.00)).isInstanceOf(UsageLimitExceededException.class);

        clock.advance(Duration.ofHours(14));
        run(client, 1.00, 0.20);
        assertThat(limiter.usage(client).spentUsd()).isEqualTo(0.20);
    }

    @Test
    void aRequestThatFailsBeforeItIsChargedCostsNothing() {
        AccessProperties.Client client = client(100, 5, 1.00);
        try (UsageLimiter.Permit permit = limiter.acquire(client, 1.00)) {
            assertThat(permit).isNotNull();
        }
        assertThat(limiter.usage(client).spentUsd()).isZero();
    }

    @Test
    void refusesARequestThatCanCostMoreThanTheWholeDailyBudgetWithoutARetryTime() {
        AccessProperties.Client client = client(100, 5, 2.00);

        assertThatThrownBy(() -> limiter.acquire(client, 3.50))
                .isInstanceOf(UsageLimitExceededException.class)
                .hasMessageContaining("more than the daily budget of $2.00")
                .extracting(e -> ((UsageLimitExceededException) e).retryAfterSeconds())
                .isEqualTo(-1L);
    }

    @Test
    void clientsHaveSeparateLimits() {
        AccessProperties.Client acme = client(1, 5, 100);
        AccessProperties.Client other = new AccessProperties.Client("other", "b".repeat(64), 1, 5, 100);
        run(acme, 1, 0);

        run(other, 1, 0);
        assertThatThrownBy(() -> limiter.acquire(acme, 1)).isInstanceOf(UsageLimitExceededException.class);
    }

    @Test
    void withoutAClientNothingIsLimited() {
        for (int i = 0; i < 100; i++) {
            limiter.acquire(null, 1_000).close();
        }
    }
}
