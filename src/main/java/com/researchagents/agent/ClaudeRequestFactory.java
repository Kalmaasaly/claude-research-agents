package com.researchagents.agent;

import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.config.ResearchProperties;
import org.springframework.stereotype.Component;

/** Builds the common part of every agent request: model, token limit, system prompt, fallback. */
@Component
public class ClaudeRequestFactory {

    /** If a safety classifier declines a request, the API retries it on a fallback model. */
    static final String SERVER_SIDE_FALLBACK_BETA = "server-side-fallback-2026-07-01";

    private final ResearchProperties properties;

    public ClaudeRequestFactory(ResearchProperties properties) {
        this.properties = properties;
    }

    public MessageCreateParams.Builder newRequest(String systemPrompt) {
        MessageCreateParams.Builder request = MessageCreateParams.builder()
                .model(properties.model())
                .maxTokens(properties.maxTokens())
                .system(systemPrompt);
        if (supportsServerSideFallback(properties.model())) {
            request.addBeta(SERVER_SIDE_FALLBACK_BETA).fallbacksDefault();
        }
        return request;
    }

    /** Haiku models have no server-side fallback, so the parameter is not sent for them. */
    static boolean supportsServerSideFallback(String model) {
        return !model.contains("haiku");
    }
}
