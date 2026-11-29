package com.researchagents.api.dto;

/** Output of the analysis agent. */
public record AnalysisResult(String findings, String stopReason, Usage usage) {
}
