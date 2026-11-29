package com.researchagents.api.dto;

/** One task the coordinator handed to a specialist agent. */
public record Delegation(
        int step,
        String agent,
        String task,
        Status status,
        Integer searchId,
        Integer sourcesFound,
        long durationMs,
        double costUsd) {

    public enum Status {
        /** The agent finished and its result was returned to the coordinator. */
        COMPLETED,
        /** The agent failed; the error was returned to the coordinator. */
        FAILED,
        /** Not run because the delegation budget was used up. */
        REJECTED
    }
}
