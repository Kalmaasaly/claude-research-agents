package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaJsonOutputFormat;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.researchagents.api.dto.Evaluation;
import com.researchagents.api.dto.ResearchReport;
import com.researchagents.config.ResearchProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Grades a finished report. It is deliberately <b>not</b> one of the coordinator's agents: it has no
 * tools, no team membership, and a fresh context on every call, so the agents that did the work never
 * grade their own work. It only judges; it never rewrites the report.
 */
@Component
public class EvaluatorAgent {

    private static final Logger log = LoggerFactory.getLogger(EvaluatorAgent.class);

    static final String SYSTEM_PROMPT = """
            You are a research quality evaluator. You receive a research request and the
            report produced for it, as JSON, and today's date. Judge the report against
            four criteria:

            1. Coverage: does it answer every part of the request?
            2. Source diversity: is each major finding backed by multiple independent sources?
            3. Recency: are time-sensitive findings backed by current sources? Use the
               references' published dates and today's date.
            4. Gaps: which open gaps could targeted follow-up research fill?

            Score the report from 1 to 10. Set meets_criteria to true only if the score is
            %d or higher AND no fillable gaps remain.

            For every fillable gap or coverage hole, write one focused, searchable follow-up
            query. Distinguish fillable gaps from inherent limitations (for example "no
            long-term studies exist yet"): an inherent limitation cannot be searched away,
            so write no query for it. Write at most %d queries, the highest-value ones.
            If meets_criteria is true, follow_up_queries is empty.

            Keep the assessment to three sentences or fewer. Judge only: do not rewrite
            the report, and do not add facts of your own.""";

    static final String INPUT_PREFIX = "Evaluate this research report:\n";

    /** JSON schema of the verdict; insertion-ordered so it serializes identically on every call. */
    static final Map<String, Object> EVALUATION_SCHEMA = schema();

    private static Map<String, Object> schema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("meets_criteria", Map.of("type", "boolean"));
        properties.put("score", Map.of("type", "integer", "description", "Quality score from 1 to 10"));
        properties.put("assessment", Map.of("type", "string",
                "description", "Why this score, in three sentences or fewer"));
        properties.put("follow_up_queries", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "Focused web searches that could fill the fillable gaps"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("meets_criteria", "score", "assessment", "follow_up_queries"));
        schema.put("additionalProperties", false);
        return schema;
    }

    private final AnthropicClient client;
    private final ClaudeRequestFactory requests;
    private final CostCalculator costs;
    private final ResearchProperties.Refinement settings;
    private final ObjectMapper json;
    private final Clock clock;

    @Autowired
    public EvaluatorAgent(AnthropicClient client, ClaudeRequestFactory requests, CostCalculator costs,
            ResearchProperties properties, ObjectMapper json) {
        this(client, requests, costs, properties, json, Clock.systemDefaultZone());
    }

    EvaluatorAgent(AnthropicClient client, ClaudeRequestFactory requests, CostCalculator costs,
            ResearchProperties properties, ObjectMapper json, Clock clock) {
        this.client = client;
        this.requests = requests;
        this.costs = costs;
        this.settings = properties.refinement();
        this.json = json;
        this.clock = clock;
    }

    public Evaluation evaluate(String question, ResearchReport report) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("today", LocalDate.now(clock).toString());
        input.put("researchRequest", question);
        input.put("report", report);

        BetaMessage response = client.beta().messages().create(
                requests.newRequest(systemPrompt())
                        .outputConfig(BetaOutputConfig.builder().format(outputFormat()).build())
                        .addUserMessage(INPUT_PREFIX + toJson(input))
                        .build());
        com.researchagents.api.dto.Usage usage = costs.usage(response.usage());

        StringBuilder text = new StringBuilder();
        for (BetaContentBlock block : response.content()) {
            block.text().ifPresent(t -> text.append(t.text()));
        }
        String stopReason = SearchAgent.stopReasonOf(response);
        if (text.isEmpty()) {
            throw new AgentException("The evaluator returned no text (stop reason: " + stopReason + ")");
        }
        Verdict verdict = parse(text.toString(), stopReason);
        Evaluation evaluation = enforce(verdict, usage);
        log.info("Evaluation: score {}/10, meets criteria {}, {} follow-up queries",
                evaluation.score(), evaluation.meetsCriteria(), evaluation.followUpQueries().size());
        return evaluation;
    }

    String systemPrompt() {
        return SYSTEM_PROMPT.formatted(settings.minScore(), settings.maxFollowUpQueries());
    }

    /**
     * The rules are checked in code too, so a lenient verdict cannot end refinement early: the report
     * meets the criteria only with the minimum score and no follow-up query, and at most the configured
     * number of distinct queries is kept.
     */
    Evaluation enforce(Verdict verdict, com.researchagents.api.dto.Usage usage) {
        int score = Math.max(1, Math.min(10, verdict.score()));
        List<String> queries = verdict.followUpQueries() == null ? List.of() : verdict.followUpQueries().stream()
                .filter(q -> q != null && !q.isBlank())
                .map(String::strip)
                .distinct()
                .limit(settings.maxFollowUpQueries())
                .toList();
        boolean meets = verdict.meetsCriteria() && score >= settings.minScore();
        return new Evaluation(meets, score, verdict.assessment(), meets ? List.of() : queries, usage);
    }

    Verdict parse(String text, String stopReason) {
        try {
            return json.readValue(text.strip(), Verdict.class);
        } catch (JsonProcessingException e) {
            throw new AgentException("The evaluator did not return a verdict matching the schema (stop reason: "
                    + stopReason + "): " + e.getOriginalMessage(), e);
        }
    }

    static BetaJsonOutputFormat outputFormat() {
        BetaJsonOutputFormat.Schema.Builder schema = BetaJsonOutputFormat.Schema.builder();
        EVALUATION_SCHEMA.forEach((key, value) -> schema.putAdditionalProperty(key, JsonValue.from(value)));
        return BetaJsonOutputFormat.builder().schema(schema.build()).build();
    }

    private String toJson(Object value) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AgentException("Could not serialize the report for evaluation", e);
        }
    }

    /** The evaluator's raw answer, before the rules are enforced. */
    record Verdict(
            @JsonProperty("meets_criteria") boolean meetsCriteria,
            int score,
            String assessment,
            @JsonProperty("follow_up_queries") List<String> followUpQueries) {
    }
}
