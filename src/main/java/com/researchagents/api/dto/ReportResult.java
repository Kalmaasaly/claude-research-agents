package com.researchagents.api.dto;

/** Output of the report agent: the final Markdown report. */
public record ReportResult(String report, String stopReason, Usage usage) {
}
