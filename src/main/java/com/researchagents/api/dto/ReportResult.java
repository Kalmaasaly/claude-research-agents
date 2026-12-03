package com.researchagents.api.dto;

/**
 * Output of the report agent: the structured report as the agent returned it, and the same
 * report rendered as Markdown.
 */
public record ReportResult(ResearchReport structured, String report, String stopReason, Usage usage) {
}
