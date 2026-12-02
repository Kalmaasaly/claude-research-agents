package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaMessage;
import com.researchagents.api.dto.ReportResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns the finished synthesis into a cited research report in Markdown.
 * It has no tools, so it can only cite the sources that reached it through the synthesis.
 */
@Component
public class ReportAgent {

    private static final Logger log = LoggerFactory.getLogger(ReportAgent.class);

    static final String SYSTEM_PROMPT = """
            You are a research report agent.
            You receive a synthesis containing conclusions, confidence levels,
            conflicts, gaps, and source URLs. Write a research report in
            Markdown with this structure:

            # [Title]
            ## Executive Summary
            Three to five sentences. The answer, up front.
            ## Findings
            The conclusions, organized by theme. Every factual claim ends
            with a numbered citation like [1] or [2, 3].
            ## Conflicting Evidence
            Conflicts from the synthesis, including any left unresolved,
            with citations for each position.
            ## Confidence and Limitations
            The confidence level of each major conclusion and the gaps the
            research did not cover.
            ## References
            A numbered list. Each entry: title, URL, publication date if known.

            Citation rules, non-negotiable:
            - Cite only sources present in the synthesis you received.
              Never add a source from your own knowledge.
            - Every claim in Findings carries at least one citation number.
            - Every reference number is used at least once in the body.
            - If a claim in the synthesis has no source URL, exclude the
              claim or list it explicitly under Limitations as unsourced.

            Do not search the web. Do not invent, infer, or complete URLs.
            Output only the report.""";

    static final String INPUT_PREFIX = "Write the research report from this synthesis:\n";

    private final AnthropicClient client;
    private final ClaudeRequestFactory requests;
    private final CostCalculator costs;
    private final ObjectMapper json;

    public ReportAgent(AnthropicClient client, ClaudeRequestFactory requests, CostCalculator costs,
            ObjectMapper json) {
        this.client = client;
        this.requests = requests;
        this.costs = costs;
        this.json = json;
    }

    /**
     * @param question  the original research request, so the report answers what was asked
     * @param title     a suggested report title from the coordinator (may be blank)
     * @param synthesis the full synthesis text, passed unchanged
     */
    public ReportResult write(String question, String title, String synthesis) {
        if (synthesis == null || synthesis.isBlank()) {
            throw new AgentException("There is no synthesis to write a report from");
        }

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("researchRequest", question);
        input.put("suggestedTitle", title == null ? "" : title.strip());
        input.put("synthesis", synthesis);

        log.info("Writing the research report");
        BetaMessage response = client.beta().messages().create(
                requests.newRequest(SYSTEM_PROMPT)
                        .addUserMessage(INPUT_PREFIX + toJson(input))
                        .build());

        StringBuilder report = new StringBuilder();
        for (BetaContentBlock block : response.content()) {
            block.text().ifPresent(text -> report.append(text.text()));
        }

        String stopReason = SearchAgent.stopReasonOf(response);
        if (report.isEmpty()) {
            throw new AgentException("The report agent returned no text (stop reason: " + stopReason + ")");
        }
        return new ReportResult(report.toString().strip(), stopReason, costs.usage(response.usage()));
    }

    private String toJson(Object value) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AgentException("Could not serialize the synthesis", e);
        }
    }
}
