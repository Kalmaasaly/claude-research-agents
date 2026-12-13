package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTextBlock;
import com.anthropic.models.beta.messages.BetaUsage;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Source;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.mockito.Mockito;

final class TestFixtures {

    private TestFixtures() {
    }

    static ResearchProperties properties() {
        return properties(5.0);
    }

    static ResearchProperties properties(double maxBudgetUsd) {
        return properties(maxBudgetUsd, true);
    }

    static ResearchProperties properties(double maxBudgetUsd, boolean webSearchEnabled) {
        return properties(maxBudgetUsd, webSearchEnabled, false);
    }

    static ResearchProperties properties(double maxBudgetUsd, boolean webSearchEnabled, boolean factCheck) {
        return new ResearchProperties(
                "claude-haiku-4-5-20251001",
                16_000,
                new ResearchProperties.Pricing(4.0, 20.0, 10.0),
                new ResearchProperties.Search(10, 5, webSearchEnabled),
                new ResearchProperties.Coordinator(10, 4, 2, maxBudgetUsd),
                new ResearchProperties.FactCheck(factCheck),
                new ResearchProperties.Refinement(3, 8, 3, 3.50, ""));
    }

    static ClaudeRequestFactory requests() {
        return new ClaudeRequestFactory(properties());
    }

    static CostCalculator costs() {
        return new CostCalculator(properties());
    }

    /** Thrown by {@link #capturingClient} after recording a request, so nothing is sent. */
    static final class RequestCaptured extends RuntimeException {
        RequestCaptured() {
            super("request captured; no API call made");
        }
    }

    /** A client that records the first request an agent sends, then stops it. No network, no cost. */
    static AnthropicClient capturingClient(AtomicReference<MessageCreateParams> captured) {
        AnthropicClient client = Mockito.mock(AnthropicClient.class, Mockito.RETURNS_DEEP_STUBS);
        Mockito.when(client.beta().messages().create(Mockito.any(MessageCreateParams.class)))
                .thenAnswer(invocation -> {
                    captured.set(invocation.getArgument(0));
                    throw new RequestCaptured();
                });
        return client;
    }

    /** A client whose model always answers with the given text. No network, no cost. */
    static AnthropicClient replyingClient(String text) {
        BetaTextBlock textBlock = Mockito.mock(BetaTextBlock.class);
        Mockito.when(textBlock.text()).thenReturn(text);
        BetaContentBlock block = Mockito.mock(BetaContentBlock.class);
        Mockito.when(block.text()).thenReturn(Optional.of(textBlock));
        Mockito.when(block.toolUse()).thenReturn(Optional.empty());

        BetaUsage usage = Mockito.mock(BetaUsage.class);
        Mockito.when(usage.inputTokens()).thenReturn(100L);
        Mockito.when(usage.outputTokens()).thenReturn(10L);
        Mockito.when(usage.serverToolUse()).thenReturn(Optional.empty());

        BetaMessage message = Mockito.mock(BetaMessage.class);
        Mockito.when(message.content()).thenReturn(List.of(block));
        Mockito.when(message.stopReason()).thenReturn(Optional.of(BetaStopReason.END_TURN));
        Mockito.when(message.usage()).thenReturn(usage);

        AnthropicClient client = Mockito.mock(AnthropicClient.class, Mockito.RETURNS_DEEP_STUBS);
        Mockito.when(client.beta().messages().create(Mockito.any(MessageCreateParams.class))).thenReturn(message);
        return client;
    }

    static SearchResult searchResult(List<Source> sources, String report) {
        return new SearchResult(report, List.of("example query"), sources, "end_turn", 1, Usage.NONE);
    }

    static List<Source> sources(int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(i -> new Source("Study " + i + " on passkey adoption with a descriptive title",
                        "https://example.org/passkeys/report-" + i))
                .toList();
    }

    static String userMessage(MessageCreateParams request) {
        return request.messages().get(0).content().orElseThrow().asString();
    }

    static String systemPrompt(MessageCreateParams request) {
        return request.system().orElseThrow().asString();
    }
}
