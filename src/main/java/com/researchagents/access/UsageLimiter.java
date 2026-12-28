package com.researchagents.access;

import com.researchagents.ops.CapacityExceededException;
import com.researchagents.ops.OpsAlerts;
import com.researchagents.ops.OpsProperties;
import com.researchagents.store.UsageLedger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Applies the limits: per caller, requests per minute, requests running at once and estimated spending per UTC
 * day; for everyone together, {@code ops.global-daily-budget-usd}. Before a request starts, the most it can cost
 * is reserved against the budgets, so requests running in parallel cannot pass them together; when it ends, its
 * real cost is recorded in the {@link UsageLedger} and the reservation is released.
 *
 * <p>Spending is read from the ledger, so it survives a restart. Requests per minute, running requests and
 * reservations are kept in memory: run one instance of the service.
 */
@Component
public class UsageLimiter {

    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final long CONCURRENT_RETRY_SECONDS = 30;

    private final UsageLedger ledger;
    private final OpsProperties ops;
    private final OpsAlerts alerts;
    private final Clock clock;
    private final Map<String, ClientState> states = new HashMap<>();
    private double globalReservedUsd;

    @Autowired
    public UsageLimiter(UsageLedger ledger, OpsProperties ops, OpsAlerts alerts) {
        this(ledger, ops, alerts, Clock.systemUTC());
    }

    UsageLimiter(UsageLedger ledger, OpsProperties ops, OpsAlerts alerts, Clock clock) {
        this.ledger = ledger;
        this.ops = ops;
        this.alerts = alerts;
        this.clock = clock;
    }

    /**
     * Starts a request, or throws if a limit is reached. A {@code null} client (access disabled) has no limits of
     * its own, but the global daily budget still applies.
     *
     * @param reserveUsd the most the request can cost (estimated USD)
     * @param kind       what the request does, recorded with its cost: research, refine, pipeline or search
     * @throws UsageLimitExceededException if the caller is over one of its limits
     * @throws CapacityExceededException   if everyone together reached the global daily budget
     */
    public synchronized Permit acquire(ApiClient client, double reserveUsd, String kind) {
        Instant now = clock.instant();
        Instant today = startOfDay(now);
        Instant tomorrow = today.plus(Duration.ofDays(1));
        ClientState state = null;
        if (client != null) {
            state = states.computeIfAbsent(client.id(), id -> new ClientState());
            state.prune(now);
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
            double spent = ledger.spent(client.id(), today, tomorrow);
            if (spent + state.reservedUsd + reserveUsd > client.dailyBudgetUsd()) {
                double left = Math.max(0, client.dailyBudgetUsd() - spent - state.reservedUsd);
                throw new UsageLimitExceededException(String.format(Locale.ROOT, "Daily budget reached: $%.2f of "
                        + "$%.2f is left today (UTC), and this request can cost up to $%.2f.",
                        left, client.dailyBudgetUsd(), reserveUsd), secondsUntil(now, tomorrow));
            }
        }
        double spentByAll = ledger.spentByAll(today, tomorrow);
        if (spentByAll + globalReservedUsd + reserveUsd > ops.globalDailyBudgetUsd()) {
            alerts.alert("global-budget-" + LocalDate.ofInstant(now, ZoneOffset.UTC), String.format(Locale.ROOT,
                    "Requests are being refused: the global daily budget of $%.2f is reached ($%.2f spent today, "
                            + "$%.2f reserved by running requests).",
                    ops.globalDailyBudgetUsd(), spentByAll, globalReservedUsd));
            throw new CapacityExceededException("The service has reached its capacity for today. Try again "
                    + "tomorrow.", secondsUntil(now, tomorrow));
        }
        if (state != null) {
            state.recent.addLast(now);
            state.inFlight++;
            state.reservedUsd += reserveUsd;
        }
        globalReservedUsd += reserveUsd;
        return new Permit(this, client, state, kind, reserveUsd);
    }

    /** Today's usage of {@code client}. */
    public synchronized Snapshot usage(ApiClient client) {
        Instant now = clock.instant();
        Instant today = startOfDay(now);
        ClientState state = states.computeIfAbsent(client.id(), id -> new ClientState());
        state.prune(now);
        return new Snapshot(client.id(), LocalDate.ofInstant(now, ZoneOffset.UTC),
                ledger.spent(client.id(), today, today.plus(Duration.ofDays(1))), round(state.reservedUsd),
                client.dailyBudgetUsd(), state.recent.size(), client.requestsPerMinute(), state.inFlight,
                client.maxConcurrent());
    }

    private synchronized void release(Permit permit) {
        Instant now = clock.instant();
        if (permit.charged) {
            ledger.record(new UsageLedger.Charge(permit.client == null ? null : permit.client.id(), permit.kind,
                    permit.reference, round(permit.costUsd), now));
        }
        // Recorded without a caller: it counts for everyone together, not toward the caller's budget or bill.
        double absorbedUsd = round(permit.absorbedUsd);
        if (absorbedUsd > 0) {
            ledger.record(new UsageLedger.Charge(null, permit.kind, permit.reference, absorbedUsd, now));
        }
        if (permit.state != null) {
            permit.state.inFlight--;
            permit.state.reservedUsd = Math.max(0, permit.state.reservedUsd - permit.reservedUsd);
        }
        globalReservedUsd = Math.max(0, globalReservedUsd - permit.reservedUsd);
        if ((permit.charged && permit.costUsd > 0) || absorbedUsd > 0) {
            Instant today = startOfDay(now);
            double spentByAll = ledger.spentByAll(today, today.plus(Duration.ofDays(1)));
            double threshold = ops.globalDailyBudgetUsd() * ops.spendAlertPercent() / 100.0;
            if (spentByAll >= threshold) {
                alerts.alert("spend-" + LocalDate.ofInstant(now, ZoneOffset.UTC), String.format(Locale.ROOT,
                        "Spending today is $%.2f, %d%% or more of the global daily budget of $%.2f.",
                        spentByAll, ops.spendAlertPercent(), ops.globalDailyBudgetUsd()));
            }
        }
    }

    private static Instant startOfDay(Instant now) {
        return LocalDate.ofInstant(now, ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private static long secondsUntil(Instant now, Instant then) {
        return Math.max(1, Duration.between(now, then).toSeconds());
    }

    private static double round(double usd) {
        return Math.round(usd * 10_000) / 10_000.0;
    }

    /** Today's usage of one caller, returned by {@code GET /api/v1/usage}. */
    public record Snapshot(String clientId, LocalDate day, double spentUsd, double reservedUsd,
            double dailyBudgetUsd, int requestsLastMinute, int requestsPerMinute, int running, int maxConcurrent) {
    }

    /**
     * A started request. Call {@link #charge} with its real cost, then close it when the request ends: only a
     * charged request is recorded for the caller, so a request that fails before it is charged costs the caller
     * nothing. What it had already spent is reported with {@link #absorb}.
     */
    public static final class Permit implements AutoCloseable {

        private final UsageLimiter limiter;
        private final ApiClient client;
        private final ClientState state;
        private final String kind;
        private final double reservedUsd;
        private String reference;
        private double costUsd;
        private double absorbedUsd;
        private boolean charged;
        private boolean closed;

        private Permit(UsageLimiter limiter, ApiClient client, ClientState state, String kind, double reservedUsd) {
            this.limiter = limiter;
            this.client = client;
            this.state = state;
            this.kind = kind;
            this.reservedUsd = reservedUsd;
        }

        /** The job the request belongs to, recorded with its cost. */
        public void reference(String reference) {
            this.reference = reference;
        }

        /** Records the real cost of the request. */
        public void charge(double costUsd) {
            this.costUsd = Math.max(0, costUsd);
            this.charged = true;
        }

        /** Records spending the caller does not pay for: it counts only toward the global daily budget. */
        public void absorb(double costUsd) {
            this.absorbedUsd = Math.max(0, costUsd);
        }

        @Override
        public void close() {
            synchronized (limiter) {
                if (closed) {
                    return;
                }
                closed = true;
            }
            limiter.release(this);
        }
    }

    private static final class ClientState {
        private final Deque<Instant> recent = new ArrayDeque<>();
        private int inFlight;
        private double reservedUsd;

        void prune(Instant now) {
            while (!recent.isEmpty() && !recent.peekFirst().plus(WINDOW).isAfter(now)) {
                recent.removeFirst();
            }
        }
    }
}
