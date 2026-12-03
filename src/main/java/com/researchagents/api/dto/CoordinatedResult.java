package com.researchagents.api.dto;

import java.util.List;

/**
 * Output of a coordinated research request.
 *
 * @param validation the citation check of the report; {@code null} if the run ended without a report
 */
public record CoordinatedResult(
        String answer,
        String stopReason,
        ReportValidation validation,
        int coordinatorTurns,
        List<Delegation> delegations,
        Usage coordinatorUsage,
        Usage totalUsage,
        long durationMs) {
}
