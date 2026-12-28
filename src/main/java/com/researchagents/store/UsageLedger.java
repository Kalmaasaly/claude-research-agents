package com.researchagents.store;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** What each finished request cost: the daily budgets are checked against it and it is the basis for billing. */
public interface UsageLedger {

    /**
     * @param clientId  the caller; {@code null} when access is disabled, and for spending no caller pays for (failed
     *                  requests and failed steps)
     * @param kind      the kind of work: research, refine, pipeline or search
     * @param reference the job id, or {@code null} for a synchronous request
     */
    record Charge(String clientId, String kind, String reference, double costUsd, Instant chargedAt) {
    }

    /** Requests and cost of one caller on one UTC day. */
    record DailyUsage(LocalDate day, String clientId, long requests, double costUsd) {
    }

    void record(Charge charge);

    /** Cost charged to {@code clientId} in [{@code from}, {@code to}). */
    double spent(String clientId, Instant from, Instant to);

    /** Cost charged to everyone, callers without an id included, in [{@code from}, {@code to}). */
    double spentByAll(Instant from, Instant to);

    /** Usage per caller per UTC day from {@code from} to {@code to}, both included, by day then caller. */
    List<DailyUsage> daily(LocalDate from, LocalDate to);
}
