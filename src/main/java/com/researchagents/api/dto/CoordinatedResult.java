package com.researchagents.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;

/**
 * Output of a coordinated research request.
 *
 * @param validation     the citation check of the report; {@code null} if the run ended without a report
 * @param factCheck      the fact-check of the report; {@code null} if it did not run
 * @param structured     the report as structured JSON, for the evaluator and the next refinement pass;
 *                       {@code null} without a report. Not part of the API response.
 * @param searchEvidence every search of this run, as the analysis agent received it (topic, summary,
 *                       sources); a later pass's fact-check needs it. Not part of the API response.
 */
public record CoordinatedResult(
        String answer,
        String stopReason,
        ReportValidation validation,
        FactCheckResult factCheck,
        int coordinatorTurns,
        List<Delegation> delegations,
        Usage coordinatorUsage,
        Usage totalUsage,
        long durationMs,
        @JsonIgnore ResearchReport structured,
        @JsonIgnore List<String> searchEvidence) {

    public CoordinatedResult {
        delegations = delegations == null ? List.of() : List.copyOf(delegations);
        searchEvidence = searchEvidence == null ? List.of() : List.copyOf(searchEvidence);
    }

    /** A result without fact-check, structured report or search evidence. */
    public CoordinatedResult(String answer, String stopReason, ReportValidation validation, int coordinatorTurns,
            List<Delegation> delegations, Usage coordinatorUsage, Usage totalUsage, long durationMs) {
        this(answer, stopReason, validation, null, coordinatorTurns, delegations, coordinatorUsage, totalUsage,
                durationMs, null, List.of());
    }
}
