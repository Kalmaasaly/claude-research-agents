package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Source;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.mockito.Mockito;

final class TestFixtures {

    private TestFixtures() {
    }

    static ResearchProperties properties() {
        return new ResearchProperties(
                "claude-haiku-4-5-20251001",
                16_000,
                new ResearchProperties.Pricing(4.0, 20.0, 10.0),
                new ResearchProperties.Search(10, 5),
                new ResearchProperties.Coordinator(10, 4, 2));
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
