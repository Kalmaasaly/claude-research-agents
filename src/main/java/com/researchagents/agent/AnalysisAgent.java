package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaMessage;
import com.researchagents.api.dto.AnalysisResult;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Usage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Reads the sources found by the search agent on one topic and extracts what they say:
 * claims with their sources, disagreements and gaps. It reports disagreements but does
 * not resolve them; that is the synthesis agent's job.
 * It has no tools, so every finding must come from the sources it is given.
 */
@Component
public class AnalysisAgent {

    private static final Logger log = LoggerFactory.getLogger(AnalysisAgent.class);

    static final String SYSTEM_PROMPT = """
            You are a research analysis agent.
            You receive a JSON object containing sources found by a search agent on a single topic.
            Extract the key findings:
            - The main claims, each tagged with the title AND URL of every
              source that supports it
            - Points where sources disagree, with each position attributed
              by title and URL
            - Gaps the sources do not cover
            Never mention a claim without its source URLs. A claim that loses
            its URL here can never be cited downstream.
            Do not resolve disagreements. Report them faithfully for the synthesis agent.
            Be complete but compact: every claim, disagreement and gap survives with its
            source URLs, but write no introduction, no filler and no prose beyond what each
            point needs. Your output shares a context window with every other analysis downstream.
            Do not search the web. Work only from the sources you are given.""";

    static final String INPUT_PREFIX = "Analyze these search results:\n";

    private final AnthropicClient client;
    private final ClaudeRequestFactory requests;
    private final CostCalculator costs;
    private final ObjectMapper json;

    public AnalysisAgent(AnthropicClient client, ClaudeRequestFactory requests, CostCalculator costs,
            ObjectMapper json) {
        this.client = client;
        this.requests = requests;
        this.costs = costs;
        this.json = json;
    }

    public AnalysisResult analyze(String topic, SearchResult search) {
        if (search.sources().isEmpty() && search.report().isBlank()) {
            throw new AgentException("The search returned no sources to analyze");
        }

        // The full search output is passed as JSON; nothing is truncated.
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("topic", topic);
        input.put("sources", search.sources());
        input.put("searchReport", search.report());

        log.info("Analyzing {} sources", search.sources().size());
        BetaMessage response = client.beta().messages().create(
                requests.newRequest(SYSTEM_PROMPT)
                        .addUserMessage(INPUT_PREFIX + toJson(input))
                        .build());
        Usage usage = costs.usage(response.usage());

        StringBuilder findings = new StringBuilder();
        for (BetaContentBlock block : response.content()) {
            block.text().ifPresent(text -> findings.append(text.text()));
        }

        String stopReason = SearchAgent.stopReasonOf(response);
        if (findings.isEmpty()) {
            throw new AgentException("The analysis agent returned no findings (stop reason: " + stopReason + ")");
        }
        return new AnalysisResult(findings.toString().strip(), stopReason, usage);
    }

    private String toJson(Object value) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AgentException("Could not serialize the search results", e);
        }
    }
}
