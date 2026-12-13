package com.researchagents.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * The evaluator's verdict on one report.
 *
 * @param meetsCriteria   true if the report is good enough to stop refining
 * @param score           1 to 10
 * @param assessment      a short explanation of the score
 * @param followUpQueries focused web searches that could fill the report's fillable gaps (at most three)
 * @param usage           tokens and estimated cost of the evaluation
 */
public record Evaluation(
        @JsonProperty("meets_criteria") boolean meetsCriteria,
        int score,
        String assessment,
        @JsonProperty("follow_up_queries") List<String> followUpQueries,
        Usage usage) {

    public Evaluation {
        assessment = assessment == null ? "" : assessment;
        followUpQueries = followUpQueries == null ? List.of() : List.copyOf(followUpQueries);
        usage = usage == null ? Usage.NONE : usage;
    }
}
