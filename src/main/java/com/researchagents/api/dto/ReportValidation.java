package com.researchagents.api.dto;

import java.util.List;

/**
 * Result of checking the report's citations in code.
 *
 * @param passed          true if the returned report has no problems
 * @param retried         true if the report agent was asked once to fix the problems
 * @param problems        problems still present in the returned report
 * @param initialProblems problems found in the first version of the report
 */
public record ReportValidation(boolean passed, boolean retried, List<String> problems,
        List<String> initialProblems) {

    public ReportValidation {
        problems = problems == null ? List.of() : List.copyOf(problems);
        initialProblems = initialProblems == null ? List.of() : List.copyOf(initialProblems);
    }
}
