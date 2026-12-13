package com.researchagents.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** Settings bound from the {@code research.*} section of application.yml. */
@Validated
@ConfigurationProperties(prefix = "research")
public record ResearchProperties(
        @NotBlank String model,
        @Positive long maxTokens,
        @NotNull @Valid Pricing pricing,
        @NotNull @Valid Search search,
        @NotNull @Valid Coordinator coordinator,
        @NotNull @Valid FactCheck factCheck,
        @NotNull @Valid Refinement refinement) {

    /** Model prices, used only to estimate the cost of a request. */
    public record Pricing(
            @PositiveOrZero double inputUsdPerMtok,
            @PositiveOrZero double outputUsdPerMtok,
            @PositiveOrZero double webSearchUsdPer1k) {
    }

    /**
     * Limits for one search task.
     *
     * @param webSearchEnabled gives the search agent its web search tool (default {@code true}).
     *                         Set to {@code false} only to test how the system behaves when the
     *                         search agent cannot find anything.
     */
    public record Search(
            @Positive long maxWebSearches,
            @PositiveOrZero int maxContinuations,
            @DefaultValue("true") boolean webSearchEnabled) {
    }

    /**
     * Limits for one coordinated research request.
     *
     * @param maxBudgetUsd cost ceiling of one run (estimated USD); once spending passes it, no new
     *                     delegation starts and the run stops with {@code budget_exceeded}
     */
    public record Coordinator(
            @Positive int maxTurns,
            @Positive int maxSearchDelegations,
            @Positive int maxAnalysisDelegations,
            @Positive double maxBudgetUsd) {
    }

    /**
     * The fact-check agent.
     *
     * @param enabled registers fact_check_agent with the coordinator by default; a request can override it
     */
    public record FactCheck(boolean enabled) {
    }

    /**
     * Iterative refinement: evaluate the report, research its gaps, merge, repeat.
     *
     * @param maxPasses          research passes per request, the initial pass included
     * @param minScore           evaluator score (1-10) a report needs to meet the criteria
     * @param maxFollowUpQueries follow-up searches per refinement pass
     * @param maxTotalUsd        cost ceiling of the whole refined run (estimated USD). A new pass starts only
     *                           if the spending so far plus one full pass budget
     *                           ({@code coordinator.max-budget-usd}) stays within it.
     * @param outputDir          folder the final report is saved to as Markdown; blank to not save it
     */
    public record Refinement(
            @Positive int maxPasses,
            @Min(1) @Max(10) int minScore,
            @Positive int maxFollowUpQueries,
            @Positive double maxTotalUsd,
            String outputDir) {
    }
}
