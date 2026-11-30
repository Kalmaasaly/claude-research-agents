package com.researchagents.agent;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ClaudeRequestFactoryTest {

    @Test
    void haikuModelsGetNoServerSideFallback() {
        assertThat(ClaudeRequestFactory.supportsServerSideFallback("claude-haiku-4-5-20251001")).isFalse();
        assertThat(ClaudeRequestFactory.supportsServerSideFallback("claude-haiku-5-5")).isFalse();
    }

    @Test
    void otherModelsKeepServerSideFallback() {
        assertThat(ClaudeRequestFactory.supportsServerSideFallback("claude-opus-5-5")).isTrue();
        assertThat(ClaudeRequestFactory.supportsServerSideFallback("claude-sonnet-5-5")).isTrue();
    }

    @Test
    void configuredHaikuRequestSendsNoFallbackBeta() {
        var params = new ClaudeRequestFactory(TestFixtures.properties())
                .newRequest("system")
                .addUserMessage("hi")
                .build();

        assertThat(params.betas()).isEmpty();
    }
}
