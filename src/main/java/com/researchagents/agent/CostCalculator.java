package com.researchagents.agent;

import com.anthropic.models.beta.messages.BetaUsage;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import org.springframework.stereotype.Component;

/** Turns token and web-search counts into an estimated cost, using the configured prices. */
@Component
public class CostCalculator {

    private final ResearchProperties.Pricing pricing;

    public CostCalculator(ResearchProperties properties) {
        this.pricing = properties.pricing();
    }

    public Usage usage(long inputTokens, long outputTokens, long webSearches) {
        double cost = inputTokens * pricing.inputUsdPerMtok() / 1_000_000
                + outputTokens * pricing.outputUsdPerMtok() / 1_000_000
                + webSearches * pricing.webSearchUsdPer1k() / 1_000;
        return new Usage(inputTokens, outputTokens, webSearches, Usage.roundUsd(cost));
    }

    /** The usage of one response, also added to the open {@link CostMeter}: call it once, before anything can fail. */
    public Usage usage(BetaUsage usage) {
        long webSearches = usage.serverToolUse().map(u -> u.webSearchRequests()).orElse(0L);
        Usage result = usage(usage.inputTokens(), usage.outputTokens(), webSearches);
        CostMeter.add(result.estimatedCostUsd());
        return result;
    }
}
