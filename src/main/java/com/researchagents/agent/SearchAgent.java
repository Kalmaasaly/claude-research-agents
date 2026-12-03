package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaWebSearchResultBlock;
import com.anthropic.models.beta.messages.BetaWebSearchTool20250305;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Source;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Finds sources on one topic using Claude's server-side web search tool.
 * It reports what each source says and draws no conclusions.
 */
@Component
public class SearchAgent {

    private static final Logger log = LoggerFactory.getLogger(SearchAgent.class);

    static final String SYSTEM_PROMPT = """
            You are a research search agent.
            Search the web for the topic you are given.
            Find at least five distinct, credible sources.
            For each source, report the title, the URL, the publication date if available
            and a two-sentence summary of what it says.
            Do not analyze or draw conclusions. Only search and report.""";

    private final AnthropicClient client;
    private final ClaudeRequestFactory requests;
    private final CostCalculator costs;
    private final ResearchProperties.Search limits;

    public SearchAgent(AnthropicClient client, ClaudeRequestFactory requests, CostCalculator costs,
            ResearchProperties properties) {
        this.client = client;
        this.requests = requests;
        this.costs = costs;
        this.limits = properties.search();
    }

    public SearchResult search(String topic) {
        MessageCreateParams.Builder request = requests.newRequest(SYSTEM_PROMPT).addUserMessage(topic);
        if (limits.webSearchEnabled()) {
            request.addTool(BetaWebSearchTool20250305.builder()
                    .maxUses(limits.maxWebSearches())
                    .build());
        } else {
            // Same prompt and limits, but no way to search: used to test failure handling.
            log.warn("Web search is disabled (research.search.web-search-enabled=false); "
                    + "the search agent cannot search for: {}", topic);
        }

        StringBuilder report = new StringBuilder();
        List<String> queries = new ArrayList<>();
        Map<String, Source> sources = new LinkedHashMap<>();
        Usage usage = Usage.NONE;
        int modelCalls = 0;
        BetaMessage response;

        while (true) {
            response = client.beta().messages().create(request.build());
            modelCalls++;
            usage = usage.plus(costs.usage(response.usage()));

            for (BetaContentBlock block : response.content()) {
                block.text().ifPresent(text -> report.append(text.text()));
                block.serverToolUse().ifPresent(call -> {
                    String query = queryOf(call._input());
                    queries.add(query);
                    log.info("[web_search] {}", query);
                });
                block.webSearchToolResult().ifPresent(result -> {
                    // A failed search is returned as an error object, not thrown.
                    result.content().error().ifPresent(e -> log.warn("web_search error: {}", e.errorCode()));
                    result.content().resultBlocks().ifPresent(results -> {
                        for (BetaWebSearchResultBlock r : results) {
                            sources.putIfAbsent(r.url(), new Source(r.title(), r.url()));
                        }
                    });
                });
            }

            boolean paused = response.stopReason().map(BetaStopReason.PAUSE_TURN::equals).orElse(false);
            if (!paused || modelCalls > limits.maxContinuations()) {
                break;
            }
            // A long server-side turn was paused: send it back unchanged so Claude continues.
            request.addMessage(response);
        }

        return new SearchResult(
                report.toString().strip(),
                queries,
                List.copyOf(sources.values()),
                stopReasonOf(response),
                modelCalls,
                usage);
    }

    static String stopReasonOf(BetaMessage response) {
        return response.stopReason().map(BetaStopReason::asString).orElse("unknown");
    }

    private static String queryOf(JsonValue input) {
        try {
            Object query = input.convert(Map.class).get("query");
            return query != null ? query.toString() : input.toString();
        } catch (RuntimeException e) {
            return input.toString();
        }
    }
}
