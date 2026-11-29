package com.researchagents.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Settings bound from the {@code research.*} section of application.yml. */
@Validated
@ConfigurationProperties(prefix = "research")
public record ResearchProperties(
        @NotBlank String model,
        @Positive long maxTokens,
        @NotNull @Valid Pricing pricing,
        @NotNull @Valid Search search,
        @NotNull @Valid Coordinator coordinator) {

    /** Model prices, used only to estimate the cost of a request. */
    public record Pricing(
            @PositiveOrZero double inputUsdPerMtok,
            @PositiveOrZero double outputUsdPerMtok,
            @PositiveOrZero double webSearchUsdPer1k) {
    }

    /** Limits for one search task. */
    public record Search(
            @Positive long maxWebSearches,
            @PositiveOrZero int maxContinuations) {
    }

    /** Limits for one coordinated research request. */
    public record Coordinator(
            @Positive int maxTurns,
            @Positive int maxSearchDelegations,
            @Positive int maxAnalysisDelegations) {
    }
}
