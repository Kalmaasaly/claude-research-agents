package com.researchagents.api.dto;

import java.util.List;

/**
 * One research pass of a refined run: what it searched for, what the coordinator did, and how the
 * evaluator scored the report it produced.
 *
 * @param number          1 for the initial pass, 2 and up for refinement passes
 * @param followUpQueries the evaluator's queries this pass researched; empty for the initial pass
 * @param run             the coordinator run of this pass
 * @param evaluation      the evaluator's verdict on this pass's report; {@code null} if it was not evaluated
 */
public record ResearchPass(int number, List<String> followUpQueries, CoordinatedResult run, Evaluation evaluation) {

    public ResearchPass {
        followUpQueries = followUpQueries == null ? List.of() : List.copyOf(followUpQueries);
    }

    /** Estimated cost of the pass, its evaluation included. */
    public double costUsd() {
        double evaluationCost = evaluation == null ? 0 : evaluation.usage().estimatedCostUsd();
        return Usage.roundUsd(run.totalUsage().estimatedCostUsd() + evaluationCost);
    }
}
