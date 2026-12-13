package com.researchagents.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * The report agent's output contract: a research report with a fixed structure.
 * Citation numbers in findings and conflicts point to {@link Reference#number()}.
 * {@code openGaps} lists what the research did not cover, each as a short searchable phrase:
 * the evaluator turns them into follow-up searches.
 */
public record ResearchReport(
        String title,
        @JsonProperty("executive_summary") String executiveSummary,
        List<Finding> findings,
        @JsonProperty("conflicting_evidence") List<Conflict> conflictingEvidence,
        @JsonProperty("confidence_and_limitations") String confidenceAndLimitations,
        @JsonProperty("open_gaps") List<String> openGaps,
        List<Reference> references) {

    public ResearchReport {
        title = title == null ? "" : title;
        executiveSummary = executiveSummary == null ? "" : executiveSummary;
        findings = findings == null ? List.of() : List.copyOf(findings);
        conflictingEvidence = conflictingEvidence == null ? List.of() : List.copyOf(conflictingEvidence);
        confidenceAndLimitations = confidenceAndLimitations == null ? "" : confidenceAndLimitations;
        openGaps = openGaps == null ? List.of() : List.copyOf(openGaps);
        references = references == null ? List.of() : List.copyOf(references);
    }

    /** A report without open gaps. */
    public ResearchReport(String title, String executiveSummary, List<Finding> findings,
            List<Conflict> conflictingEvidence, String confidenceAndLimitations, List<Reference> references) {
        this(title, executiveSummary, findings, conflictingEvidence, confidenceAndLimitations, List.of(), references);
    }

    /** One factual claim, grouped under a theme, with the numbers of the references that support it. */
    public record Finding(String theme, String claim, List<Integer> citations) {
        public Finding {
            citations = citations == null ? List.of() : List.copyOf(citations);
        }
    }

    /** A point where sources disagree, with the numbers of the references for each position. */
    public record Conflict(String topic, String description, List<Integer> citations) {
        public Conflict {
            citations = citations == null ? List.of() : List.copyOf(citations);
        }
    }

    /** One numbered entry of the reference list. {@code published} is empty when unknown. */
    public record Reference(int number, String title, String url, String published) {
    }
}
