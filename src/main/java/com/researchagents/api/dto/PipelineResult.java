package com.researchagents.api.dto;

/** Output of the fixed pipeline: one search, then one analysis. */
public record PipelineResult(SearchResult search, AnalysisResult analysis, Usage totalUsage) {
}
