package com.researchagents.api.dto;

/** Tokens, web searches and estimated cost (USD) of one or more model calls. */
public record Usage(long inputTokens, long outputTokens, long webSearches, double estimatedCostUsd) {

    public static final Usage NONE = new Usage(0, 0, 0, 0);

    public Usage plus(Usage other) {
        return new Usage(
                inputTokens + other.inputTokens,
                outputTokens + other.outputTokens,
                webSearches + other.webSearches,
                roundUsd(estimatedCostUsd + other.estimatedCostUsd));
    }

    public static double roundUsd(double usd) {
        return Math.round(usd * 10_000) / 10_000.0;
    }
}
