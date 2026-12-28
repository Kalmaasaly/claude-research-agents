package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaMessage;
import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.SynthesisResult;
import com.researchagents.api.dto.Usage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Combines the analyses of several topics into one picture and resolves the conflicts
 * between sources. It has no tools, so it works only from the analyses it is given.
 */
@Component
public class SynthesisAgent {

    private static final Logger log = LoggerFactory.getLogger(SynthesisAgent.class);

    static final String SYSTEM_PROMPT = """
            You are a research synthesis agent.
            You receive analyses of several topics, each containing claims,
            disagreements, and gaps, all with source URLs attached.
            Produce one unified synthesis:

            1. State the overall picture that emerges across all analyses.
            2. For every conflict between sources, resolve it explicitly:
               - Prefer claims corroborated by multiple independent sources.
               - Prefer more recent sources when facts change over time.
               - Prefer primary sources over secondary reporting.
               - If the conflict cannot be resolved, say so and present
                 both positions with their support. Never split the
                 difference or average competing numbers.
            3. Attach a confidence level (high, medium, low) to each major
               conclusion, with one line explaining why.
            4. Carry forward every unresolved gap. Do not let gaps disappear.

            Preserve the source URLs on every claim and conclusion. A
            conclusion without its supporting URLs is unusable downstream.
            Do not search the web. Work only from the analyses you are given.

            Refinement passes: if you also receive previousReport (the report from an
            earlier research pass), the new analyses are follow-up research on its gaps.
            Merge them into one updated synthesis:
            - Keep every previous finding and conflict. Its citation numbers point to the
              previousReport references: carry each over as that reference's URL.
            - Add the new findings, and apply the conflict rules above between old and new.
            - Remove a gap from previousReport.open_gaps only if the new analyses filled
              it; carry every other gap forward, plus any new gap.""";

    static final String INPUT_PREFIX = "Synthesize these analyses:\n";

    /** One analysis handed to the synthesis agent. */
    public record Analysis(String focus, String findings) {
    }

    private final AnthropicClient client;
    private final ClaudeRequestFactory requests;
    private final CostCalculator costs;
    private final ObjectMapper json;

    public SynthesisAgent(AnthropicClient client, ClaudeRequestFactory requests, CostCalculator costs,
            ObjectMapper json) {
        this.client = client;
        this.requests = requests;
        this.costs = costs;
        this.json = json;
    }

    public SynthesisResult synthesize(String question, List<Analysis> analyses) {
        return synthesize(question, analyses, null);
    }

    /**
     * @param previousReport the report of the previous research pass, merged with the new analyses;
     *                       {@code null} on the first pass
     */
    public SynthesisResult synthesize(String question, List<Analysis> analyses, ResearchReport previousReport) {
        if (analyses.isEmpty()) {
            throw new AgentException("There are no analyses to synthesize");
        }

        // Every analysis is passed in full; nothing is shortened.
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("researchRequest", question);
        input.put("analyses", analyses);
        if (previousReport != null) {
            input.put("previousReport", previousReport);
        }

        log.info("Synthesizing {} analyses{}", analyses.size(),
                previousReport == null ? "" : " with the previous report");
        BetaMessage response = client.beta().messages().create(
                requests.newRequest(SYSTEM_PROMPT)
                        .addUserMessage(INPUT_PREFIX + toJson(input))
                        .build());
        Usage usage = costs.usage(response.usage());

        StringBuilder synthesis = new StringBuilder();
        for (BetaContentBlock block : response.content()) {
            block.text().ifPresent(text -> synthesis.append(text.text()));
        }

        String stopReason = SearchAgent.stopReasonOf(response);
        if (synthesis.isEmpty()) {
            throw new AgentException("The synthesis agent returned no text (stop reason: " + stopReason + ")");
        }
        return new SynthesisResult(synthesis.toString().strip(), stopReason, usage);
    }

    private String toJson(Object value) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AgentException("Could not serialize the analyses", e);
        }
    }
}
