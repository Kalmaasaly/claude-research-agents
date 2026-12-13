package com.researchagents.access;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Applies each client's limits: requests per minute, requests running at once and estimated spending per UTC
 * day. Before a request starts, the most it can cost is reserved against the daily budget, so requests running
 * in parallel cannot pass it together; when it ends, the reservation is replaced by its real cost.
 *
 * <p>Usage is kept in memory: it resets when the service restarts and is not shared between instances.
 */
@Component
public class UsageLimiter {

    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final long CONCURRENT_RETRY_SECONDS = 30;

    private final Clock clock;
    private final Map<String, ClientState> states = new ConcurrentHashMap<>();

    @Autowired
    public UsageLimiter() {
        this(Clock.systemUTC());
    }

    UsageLimiter(Clock clock) {
        this.clock = clock;
    }

    /**
     * Starts a request for {@code client}, or throws {@link UsageLimitExceededException} if a limit is reached.
     * A {@code null} client (access disabled) is not limited.
     *
     * @param reserveUsd the most the request can cost (estimated USD)
     */
    public Permit acquire(AccessProperties.Client client, double reserveUsd) {
        if (client == null) {
            return Permit.UNLIMITED;
        }
        ClientState state = states.computeIfAbsent(client.id(), id -> new ClientState());
        synchronized (state) {
            Instant now = clock.instant();
            state.roll(now);
            if (state.recent.size() >= client.requestsPerMinute()) {
                long wait = Math.max(1, Duration.between(now, state.recent.peekFirst().plus(WINDOW)).toSeconds() + 1);
                throw new UsageLimitExceededException("Rate limit reached: " + client.requestsPerMinute()
                        + " requests per minute.", wait);
            }
            if (state.inFlight >= client.maxConcurrent()) {
                throw new UsageLimitExceededException("Too many requests running at once: the limit is "
                        + client.maxConcurrent() + ". Wait for one to finish.", CONCURRENT_RETRY_SECONDS);
            }
            if (reserveUsd > client.dailyBudgetUsd()) {
                throw new UsageLimitExceededException(String.format(Locale.ROOT, "This request can cost up to "
                        + "$%.2f, more than the daily budget of $%.2f.", reserveUsd, client.dailyBudgetUsd()), -1);
            }
            if (state.spentUsd + state.reservedUsd + reserveUsd > client.dailyBudgetUsd()) {
                double left = Math.max(0, client.dailyBudgetUsd() - state.spentUsd - state.reservedUsd);
                throw new UsageLimitExceededException(String.format(Locale.ROOT, "Daily budget reached: $%.2f of "
                        + "$%.2f is left today (UTC), and this request can cost up to $%.2f.",
                        left, client.dailyBudgetUsd(), reserveUsd), secondsUntilTomorrow(now));
            }
            state.recent.addLast(now);
            state.inFlight++;
            state.reservedUsd += reserveUsd;
        }
        return new Permit(state, reserveUsd);
    }

    /** Today's usage of {@code client}. */
    public Snapshot usage(AccessProperties.Client client) {
        ClientState state = states.computeIfAbsent(client.id(), id -> new ClientState());
        synchronized (state) {
            Instant now = clock.instant();
            state.roll(now);
            return new Snapshot(client.id(), state.day, round(state.spentUsd), round(state.reservedUsd),
                    client.dailyBudgetUsd(), state.recent.size(), client.requestsPerMinute(), state.inFlight,
                    client.maxConcurrent());
        }
    }

    private static long secondsUntilTomorrow(Instant now) {
        Instant midnight = LocalDate.ofInstant(now, ZoneOffset.UTC).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return Math.max(1, Duration.between(now, midnight).toSeconds());
    }

    private static double round(double usd) {
        return Math.round(usd * 10_000) / 10_000.0;
    }

    /** Today's usage of one client, returned by {@code GET /api/v1/usage}. */
    public record Snapshot(String clientId, LocalDate day, double spentUsd, double reservedUsd,
            double dailyBudgetUsd, int requestsLastMinute, int requestsPerMinute, int running, int maxConcurrent) {
    }

    /** A started request. Call {@link #charge} with its real cost, then close it when the request ends. */
    public static final class Permit implements AutoCloseable {

        static final Permit UNLIMITED = new Permit(null, 0);

        private final ClientState state;
        private final double reservedUsd;
        private double costUsd;
        private boolean closed;

        private Permit(ClientState state, double reservedUsd) {
            this.state = state;
            this.reservedUsd = reservedUsd;
        }

        /** Records the real cost of the request. A request that fails before this is charged nothing. */
        public void charge(double costUsd) {
            this.costUsd = Math.max(0, costUsd);
        }

        @Override
        public void close() {
            if (state == null) {
                return;
            }
            synchronized (state) {
                if (closed) {
                    return;
                }
                closed = true;
                state.inFlight--;
                state.reservedUsd = Math.max(0, state.reservedUsd - reservedUsd);
                state.spentUsd += costUsd;
            }
        }
    }

    private static final class ClientState {
        private final Deque<Instant> recent = new ArrayDeque<>();
        private LocalDate day;
        private int inFlight;
        private double reservedUsd;
        private double spentUsd;

        /** Drops requests older than a minute and starts a new budget at UTC midnight. */
        void roll(Instant now) {
            while (!recent.isEmpty() && !recent.peekFirst().plus(WINDOW).isAfter(now)) {
                recent.removeFirst();
            }
            LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
            if (!today.equals(day)) {
                day = today;
                spentUsd = 0;
            }
        }
    }
}
