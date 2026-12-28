package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaJsonOutputFormat;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.researchagents.api.dto.FactCheckResult;
import com.researchagents.api.dto.FactCheckResult.Issue;
import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.Usage;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The sixth agent. Gap it fills: {@link ReportValidator} only checks that citations resolve, and the
 * evaluator only samples quality; nothing checked that each cited source actually says what the claim
 * says. This agent compares every (finding, citation) pair with the search agent's summary of that
 * source. It has no tools: it works only from the evidence it is given.
 */
@Component
public class FactCheckAgent {

    private static final Logger log = LoggerFactory.getLogger(FactCheckAgent.class);

    /** Only these verdicts are issues; supported and unverifiable pairs are counted, not reported. */
    static final Set<String> ISSUE_VERDICTS = Set.of("contradicted", "overstated", "wrong_source");

    static final String SYSTEM_PROMPT = """
            You are a fact-check agent. You receive a research report as JSON (findings with
            citation numbers, and references with URLs) and the search evidence: the search
            agents' summaries of every source, each with its URL.

            Your one job: for every finding, check each citation. Find the cited reference's
            URL in the evidence and decide whether that source's summary says what the claim
            says. Verdicts:
            - supported: the summary states or clearly implies the claim.
            - contradicted: the summary says something different (another number, the
              opposite direction, a different population, period or date).
            - overstated: the summary supports only a weaker or narrower version ("may"
              became "does", one study became "studies show", a range became its top value).
            - wrong_source: the summary is about something else; the claim may be true,
              but not from this source.
            - unverifiable: the URL is not in the evidence, or its summary is too short to
              decide. A summary is shorter than its source, so missing detail is NOT a
              contradiction. When unsure between unverifiable and an issue, choose
              unverifiable.

            Output: count every (finding, citation) pair in claims_checked, count supported
            and unverifiable pairs, and list only contradicted, overstated and wrong_source
            pairs in issues. Each issue gives the finding number (1-based, in report order),
            the citation number, the verdict, and one sentence on what the source summary
            actually says. Keep the citation number on every issue: the report agent needs it
            to fix the claim without losing its source.

            Boundaries: you have no tools and do not search the web. Judge only whether the
            cited source says the claim, never whether the claim is true in the world. Do not
            rewrite the report, add sources, or judge coverage. If the report has no findings
            or the evidence is empty, return zero counts and no issues, and stop.""";

    static final String INPUT_PREFIX = "Fact-check this report against the search evidence:\n";

    static final Map<String, Object> SCHEMA = schema();

    private static Map<String, Object> schema() {
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("type", "object");
        Map<String, Object> issueProps = new LinkedHashMap<>();
        issueProps.put("finding", Map.of("type", "integer", "description", "1-based finding number"));
        issueProps.put("citation", Map.of("type", "integer", "description", "The reference number checked"));
        issueProps.put("verdict", Map.of("type", "string", "enum", List.of("contradicted", "overstated",
                "wrong_source")));
        issueProps.put("explanation", Map.of("type", "string",
                "description", "One sentence: what the source summary actually says"));
        issue.put("properties", issueProps);
        issue.put("required", List.of("finding", "citation", "verdict", "explanation"));
        issue.put("additionalProperties", false);

        Map<String, Object> props = new LinkedHashMap<>();
        props.put("claims_checked", Map.of("type", "integer"));
        props.put("supported", Map.of("type", "integer"));
        props.put("unverifiable", Map.of("type", "integer"));
        props.put("issues", Map.of("type", "array", "items", issue));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("claims_checked", "supported", "unverifiable", "issues"));
        schema.put("additionalProperties", false);
        return schema;
    }

    private final AnthropicClient client;
    private final ClaudeRequestFactory requests;
    private final CostCalculator costs;
    private final ObjectMapper json;

    public FactCheckAgent(AnthropicClient client, ClaudeRequestFactory requests, CostCalculator costs,
            ObjectMapper json) {
        this.client = client;
        this.requests = requests;
        this.costs = costs;
        this.json = json;
    }

    /**
     * @param report   the structured report to check
     * @param evidence every search this run has, as the analysis agents received it (summaries with URLs)
     */
    public FactCheckResult check(ResearchReport report, List<String> evidence) {
        if (report.findings().isEmpty() || evidence.isEmpty()) {
            log.info("Fact-check skipped: {}", report.findings().isEmpty() ? "no findings" : "no evidence");
            return new FactCheckResult(0, 0, 0, List.of(), false, Usage.NONE);
        }

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("report", Map.of("findings", report.findings(), "references", report.references()));
        input.put("evidence", String.join("\n\n", evidence));

        log.info("Fact-checking {} findings against {} searches", report.findings().size(), evidence.size());
        BetaMessage response = client.beta().messages().create(
                requests.newRequest(SYSTEM_PROMPT)
                        .outputConfig(BetaOutputConfig.builder().format(outputFormat()).build())
                        .addUserMessage(INPUT_PREFIX + toJson(input))
                        .build());
        Usage usage = costs.usage(response.usage());

        StringBuilder text = new StringBuilder();
        for (BetaContentBlock block : response.content()) {
            block.text().ifPresent(t -> text.append(t.text()));
        }
        String stopReason = SearchAgent.stopReasonOf(response);
        if (text.isEmpty()) {
            throw new AgentException("The fact-check agent returned no text (stop reason: " + stopReason + ")");
        }
        return toResult(parse(text.toString(), stopReason), report, usage);
    }

    /** Keeps only real issues that point at an existing finding and one of its own citations. */
    static FactCheckResult toResult(Raw raw, ResearchReport report, Usage usage) {
        List<Issue> issues = raw.issues() == null ? List.of() : raw.issues().stream()
                .filter(i -> ISSUE_VERDICTS.contains(i.verdict()))
                .filter(i -> i.finding() >= 1 && i.finding() <= report.findings().size())
                .filter(i -> report.findings().get(i.finding() - 1).citations().contains(i.citation()))
                .distinct()
                .toList();
        log.info("Fact-check: {} checked, {} supported, {} unverifiable, {} issue(s)",
                raw.claimsChecked(), raw.supported(), raw.unverifiable(), issues.size());
        return new FactCheckResult(raw.claimsChecked(), raw.supported(), raw.unverifiable(), issues, false, usage);
    }

    Raw parse(String text, String stopReason) {
        try {
            return json.readValue(text.strip(), Raw.class);
        } catch (JsonProcessingException e) {
            throw new AgentException("The fact-check agent did not return a result matching the schema "
                    + "(stop reason: " + stopReason + "): " + e.getOriginalMessage(), e);
        }
    }

    static BetaJsonOutputFormat outputFormat() {
        BetaJsonOutputFormat.Schema.Builder schema = BetaJsonOutputFormat.Schema.builder();
        SCHEMA.forEach((key, value) -> schema.putAdditionalProperty(key, JsonValue.from(value)));
        return BetaJsonOutputFormat.builder().schema(schema.build()).build();
    }

    private String toJson(Object value) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AgentException("Could not serialize the fact-check input", e);
        }
    }

    /** The agent's answer as returned, before invalid issues are dropped. */
    record Raw(
            @JsonProperty("claims_checked") int claimsChecked,
            int supported,
            int unverifiable,
            List<Issue> issues) {
    }
}
