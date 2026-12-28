package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaJsonOutputFormat;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.researchagents.api.dto.ReportResult;
import com.researchagents.api.dto.ResearchReport;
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
 * Turns the finished synthesis into a cited research report.
 * It has no tools, so it can only cite the sources that reached it through the synthesis.
 *
 * <p>The report is returned as JSON that must match {@link #REPORT_SCHEMA} (structured output),
 * so its shape is guaranteed and code can check the citations. The service renders it as Markdown.
 */
@Component
public class ReportAgent {

    private static final Logger log = LoggerFactory.getLogger(ReportAgent.class);

    static final String SYSTEM_PROMPT = """
            You are a research report agent.
            You receive a synthesis containing conclusions, confidence levels,
            conflicts, gaps, and source URLs. Write a research report as JSON
            with these fields:

            - title: the report title.
            - executive_summary: three to five sentences. The answer, up front.
            - findings: the conclusions, one factual claim per entry. Each entry has
              a theme (findings with the same theme are listed together), the claim,
              and citations: the numbers of the references that support it.
            - conflicting_evidence: conflicts from the synthesis, including any left
              unresolved. Each entry has a topic, a description of each position, and
              citations for the positions.
            - confidence_and_limitations: the confidence level of each major conclusion
              and the gaps the research did not cover. Markdown is allowed.
            - open_gaps: every gap from the synthesis that the research did not cover,
              one per entry, each written as a short, searchable phrase (for example
              "long-term maintainability of AI-generated code"). Keep every gap the
              synthesis carried forward; an empty list only if there is truly none.
            - references: a numbered list starting at 1. Each entry: number, title,
              url, and published (publication date, or an empty string if unknown).

            Citation rules, non-negotiable:
            - Cite only sources present in the synthesis you received.
              Never add a source from your own knowledge.
            - Every claim in findings carries at least one citation number.
            - Every citation number matches the number of an entry in references.
            - Every reference number is used at least once in findings or
              conflicting_evidence.
            - Each source appears in references only once.
            - If a claim in the synthesis has no source URL, exclude the
              claim or list it explicitly in confidence_and_limitations as unsourced.

            Do not search the web. Do not invent, infer, or complete URLs.""";

    static final String INPUT_PREFIX = "Write the research report from this synthesis:\n";

    static final String REVISE_PREFIX = """
            Your research report failed the citation check. Fix every problem listed in \
            "problems" and return the complete corrected report. Keep everything that is \
            already correct. Use only sources present in the synthesis; if a claim cannot \
            be cited, remove it or list it as unsourced in confidence_and_limitations.
            """;

    static final String CORRECT_PREFIX = """
            A fact-checker compared the claims in your research report with the summaries of \
            the sources they cite and found the issues listed in "issues". Each issue names a \
            finding (1-based, in report order), the citation it checked, and what that source \
            actually says. For each issue: rewrite the claim so it says only what the cited source \
            says, keeping its citation; or cite another source from the synthesis that does \
            support it; or remove the claim. Change nothing else. Return the complete corrected \
            report, following every citation rule.
            """;

    /** JSON schema of {@link ResearchReport}. Every object is closed and every field is required. */
    static final Map<String, Object> REPORT_SCHEMA = object(
            props(
                    "title", string("The report title"),
                    "executive_summary", string("Three to five sentences: the answer, up front"),
                    "findings", array(object(
                            props(
                                    "theme", string("Theme the claim belongs to"),
                                    "claim", string("One factual claim, without citation numbers"),
                                    "citations", citations()),
                            List.of("theme", "claim", "citations"))),
                    "conflicting_evidence", array(object(
                            props(
                                    "topic", string("What the sources disagree about"),
                                    "description", string("Each position, without citation numbers"),
                                    "citations", citations()),
                            List.of("topic", "description", "citations"))),
                    "confidence_and_limitations", string("Confidence per conclusion and research gaps"),
                    "open_gaps", Map.of("type", "array", "items", Map.of("type", "string"),
                            "description", "Gaps the research did not cover, each a short searchable phrase"),
                    "references", array(object(
                            props(
                                    "number", Map.of("type", "integer"),
                                    "title", string("Source title"),
                                    "url", string("Source URL exactly as given in the synthesis"),
                                    "published", string("Publication date, or empty if unknown")),
                            List.of("number", "title", "url", "published")))),
            List.of("title", "executive_summary", "findings", "conflicting_evidence",
                    "confidence_and_limitations", "open_gaps", "references"));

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
        return send(INPUT_PREFIX + toJson(input));
    }

    /**
     * Second chance for a report that failed {@link ReportValidator}: the agent gets its own report
     * back with the list of problems and returns a corrected version.
     */
    public ReportResult revise(String question, String synthesis, ResearchReport previous, List<String> problems) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("researchRequest", question);
        input.put("problems", problems);
        input.put("previousReport", previous);
        input.put("synthesis", synthesis);

        log.info("Revising the research report to fix {} problem(s)", problems.size());
        return send(REVISE_PREFIX + toJson(input));
    }

    /**
     * Fixes the claims a fact-checker found not to match their cited sources.
     *
     * @param issues one line per issue, as the fact-check agent reported it
     */
    public ReportResult correct(String question, String synthesis, ResearchReport previous, List<String> issues) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("researchRequest", question);
        input.put("issues", issues);
        input.put("previousReport", previous);
        input.put("synthesis", synthesis);

        log.info("Correcting the research report for {} fact-check issue(s)", issues.size());
        return send(CORRECT_PREFIX + toJson(input));
    }

    private ReportResult send(String userMessage) {
        BetaMessage response = client.beta().messages().create(
                requests.newRequest(SYSTEM_PROMPT)
                        .outputConfig(BetaOutputConfig.builder().format(outputFormat()).build())
                        .addUserMessage(userMessage)
                        .build());
        Usage usage = costs.usage(response.usage());

        StringBuilder text = new StringBuilder();
        for (BetaContentBlock block : response.content()) {
            block.text().ifPresent(t -> text.append(t.text()));
        }

        String stopReason = SearchAgent.stopReasonOf(response);
        if (text.isEmpty()) {
            throw new AgentException("The report agent returned no text (stop reason: " + stopReason + ")");
        }
        ResearchReport report = parse(text.toString(), stopReason);
        return new ReportResult(report, ReportMarkdown.render(report), stopReason, usage);
    }

    ResearchReport parse(String text, String stopReason) {
        try {
            return json.readValue(text.strip(), ResearchReport.class);
        } catch (JsonProcessingException e) {
            throw new AgentException("The report agent did not return a report matching the schema (stop reason: "
                    + stopReason + "): " + e.getOriginalMessage(), e);
        }
    }

    static BetaJsonOutputFormat outputFormat() {
        BetaJsonOutputFormat.Schema.Builder schema = BetaJsonOutputFormat.Schema.builder();
        REPORT_SCHEMA.forEach((key, value) -> schema.putAdditionalProperty(key, JsonValue.from(value)));
        return BetaJsonOutputFormat.builder().schema(schema.build()).build();
    }

    private String toJson(Object value) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AgentException("Could not serialize the synthesis", e);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Schema helpers
    // ---------------------------------------------------------------------------------------------

    private static Map<String, Object> object(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }

    private static Map<String, Object> props(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    private static Map<String, Object> string(String description) {
        return Map.of("type", "string", "description", description);
    }

    private static Map<String, Object> array(Map<String, Object> items) {
        return Map.of("type", "array", "items", items);
    }

    private static Map<String, Object> citations() {
        return Map.of("type", "array", "items", Map.of("type", "integer"),
                "description", "Numbers of the references that support this entry");
    }
}
