package com.researchagents.api.dto;

import java.util.List;

/** Output of a coordinated research request. */
public record CoordinatedResult(
        String answer,
        String stopReason,
        int coordinatorTurns,
        List<Delegation> delegations,
        Usage coordinatorUsage,
        Usage totalUsage,
        long durationMs) {
}
