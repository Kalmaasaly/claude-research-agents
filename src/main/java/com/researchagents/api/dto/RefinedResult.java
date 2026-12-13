package com.researchagents.api.dto;

import java.util.List;

/**
 * Output of iterative refinement: the best report, and every pass that led to it.
 *
 * @param answer      the returned report (Markdown), or the first pass's message if no report was written
 * @param stopReason  why refinement stopped: {@code meets_criteria}, {@code no_follow_up_queries},
 *                    {@code max_passes}, {@code budget}, {@code no_report}, {@code evaluation_failed} or
 *                    {@code refinement_failed} (a refinement pass threw; the earlier passes are kept)
 * @param bestPass    number of the pass whose report is returned (the highest score, latest on a tie)
 * @param scores      the evaluator's score of each evaluated pass, in order
 * @param passes      every pass, with its delegations and evaluation
 * @param savedTo     path of the saved Markdown report; {@code null} if none was saved
 */
public record RefinedResult(
        String answer,
        String stopReason,
        int bestPass,
        List<Integer> scores,
        List<ResearchPass> passes,
        Usage totalUsage,
        long durationMs,
        String savedTo) {

    public RefinedResult {
        scores = scores == null ? List.of() : List.copyOf(scores);
        passes = passes == null ? List.of() : List.copyOf(passes);
    }
}
