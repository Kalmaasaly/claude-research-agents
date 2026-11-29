package com.researchagents.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaContentBlockParam;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTool;
import com.anthropic.models.beta.messages.BetaToolResultBlockParam;
import com.anthropic.models.beta.messages.BetaToolUseBlock;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.api.dto.AnalysisResult;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.Delegation;
import com.researchagents.api.dto.Delegation.Status;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Source;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Coordinator strategy: Claude plans the research and delegates it.
 *
 * <p>The coordinator model has exactly two tools, {@code search_agent} and {@code analysis_agent}.
 * It has no web search of its own. It decides how to split the request, which searches to run,
 * when to analyze and how to combine the results. This class runs the tool loop:
 * <ul>
 *   <li>tool calls requested in the same turn run in parallel;</li>
 *   <li>full search results stay here and reach the analysis agent unchanged, selected by
 *       {@code search_id}; the coordinator only sees a short summary of each search;</li>
 *   <li>turns and delegations are capped by {@code research.coordinator.*}.</li>
 * </ul>
 */
@Service
public class ResearchCoordinator {

    private static final Logger log = LoggerFactory.getLogger(ResearchCoordinator.class);

    static final String SEARCH_TOOL = "search_agent";
    static final String ANALYSIS_TOOL = "analysis_agent";

    static final String SYSTEM_PROMPT = """
            You are a research coordinator managing a team of specialist agents.

            When you receive a research request:
            1. Break it into focused subtasks.
            2. Delegate each search subtask to search_agent, one topic per call.
               Searches that do not depend on each other can be requested in the same turn;
               they run in parallel.
            3. Delegate analysis of the collected results to analysis_agent, passing the
               search_ids it should analyze.
            4. If an analysis reports a gap that matters for the request and you still have
               budget, you may search once more for that gap and analyze again.
            5. Combine the analyses into one final answer.

            Never try to search the web or analyze sources yourself - you have no tool for that.
            Your job is delegation and assembly. Always report which agent handled each part.

            Budget for this request: at most %d search_agent calls and %d analysis_agent calls.""";

    private final AnthropicClient client;
    private final ClaudeRequestFactory requests;
    private final CostCalculator costs;
    private final ResearchProperties.Coordinator limits;
    private final SearchAgent searchAgent;
    private final AnalysisAgent analysisAgent;
    private final ObjectMapper json;

    public ResearchCoordinator(AnthropicClient client, ClaudeRequestFactory requests, CostCalculator costs,
            ResearchProperties properties, SearchAgent searchAgent, AnalysisAgent analysisAgent,
            ObjectMapper json) {
        this.client = client;
        this.requests = requests;
        this.costs = costs;
        this.limits = properties.coordinator();
        this.searchAgent = searchAgent;
        this.analysisAgent = analysisAgent;
        this.json = json;
    }

    public CoordinatedResult research(String question) {
        long started = System.currentTimeMillis();
        Run run = new Run();

        MessageCreateParams.Builder request = requests
                .newRequest(SYSTEM_PROMPT.formatted(limits.maxSearchDelegations(), limits.maxAnalysisDelegations()))
                .addTool(searchTool())
                .addTool(analysisTool())
                .addUserMessage(question);

        String answer = "";
        String stopReason = "max_turns";
        int turns = 0;
        Usage coordinatorUsage = Usage.NONE;

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            while (turns < limits.maxTurns()) {
                BetaMessage response = client.beta().messages().create(request.build());
                turns++;
                coordinatorUsage = coordinatorUsage.plus(costs.usage(response.usage()));

                StringBuilder text = new StringBuilder();
                List<BetaToolUseBlock> toolCalls = new ArrayList<>();
                for (BetaContentBlock block : response.content()) {
                    block.text().ifPresent(t -> text.append(t.text()));
                    block.toolUse().ifPresent(toolCalls::add);
                }

                boolean wantsTools = response.stopReason().map(BetaStopReason.TOOL_USE::equals).orElse(false);
                if (!wantsTools || toolCalls.isEmpty()) {
                    answer = text.toString().strip();
                    stopReason = SearchAgent.stopReasonOf(response);
                    break;
                }

                // Keep the coordinator's turn, run every delegation it requested in parallel,
                // and return all tool results in a single user message.
                request.addMessage(response);
                List<CompletableFuture<BetaContentBlockParam>> results = toolCalls.stream()
                        .map(call -> CompletableFuture.supplyAsync(() -> delegate(call, run), executor))
                        .toList();
                request.addUserMessageOfContentBlockParams(results.stream().map(CompletableFuture::join).toList());
            }
        }

        if (answer.isEmpty() && "max_turns".equals(stopReason)) {
            answer = "The coordinator reached the limit of " + limits.maxTurns()
                    + " turns before writing a final answer.";
        }

        Usage totalUsage = run.specialistUsage.stream().reduce(coordinatorUsage, Usage::plus);
        List<Delegation> delegations = run.delegations.stream()
                .sorted(Comparator.comparingInt(Delegation::step))
                .toList();

        return new CoordinatedResult(answer, stopReason, turns, delegations, coordinatorUsage, totalUsage,
                System.currentTimeMillis() - started);
    }

    // ---------------------------------------------------------------------------------------------
    // Tools. The descriptions tell the coordinator when to use each specialist.
    // ---------------------------------------------------------------------------------------------

    static BetaTool searchTool() {
        return BetaTool.builder()
                .name(SEARCH_TOOL)
                .description("Delegates to the search agent, which searches the web for credible sources "
                        + "on ONE specific topic and reports title, URL and a short summary for each. Use "
                        + "whenever a task requires finding new information. Returns a search_id and the "
                        + "list of sources found.")
                .inputSchema(objectSchema(
                        ordered("topic", ordered(
                                "type", "string",
                                "description", "The one focused topic to search for")),
                        List.of("topic")))
                .strict(true)
                .build();
    }

    static BetaTool analysisTool() {
        return BetaTool.builder()
                .name(ANALYSIS_TOOL)
                .description("Delegates to the analysis agent, which reads the full results of the given "
                        + "searches and extracts the claims that appear across sources, points where sources "
                        + "disagree, and gaps. Use after search results exist. It cannot search the web. "
                        + "Returns the analysis text.")
                .inputSchema(objectSchema(
                        ordered(
                                "focus", ordered(
                                        "type", "string",
                                        "description", "What the analysis should focus on"),
                                "search_ids", ordered(
                                        "type", "array",
                                        "items", ordered("type", "integer"),
                                        "description", "Ids of the searches to analyze")),
                        List.of("focus", "search_ids")))
                .strict(true)
                .build();
    }

    /** Insertion-ordered map, so tool schemas serialize identically on every run (prompt caching). */
    private static Map<String, Object> ordered(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    private static BetaTool.InputSchema objectSchema(Map<String, Object> properties, List<String> required) {
        BetaTool.InputSchema.Properties.Builder props = BetaTool.InputSchema.Properties.builder();
        properties.forEach((name, schema) -> props.putAdditionalProperty(name, JsonValue.from(schema)));
        return BetaTool.InputSchema.builder()
                .properties(props.build())
                .required(required)
                .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                .build();
    }

    // ---------------------------------------------------------------------------------------------
    // Delegation
    // ---------------------------------------------------------------------------------------------

    private BetaContentBlockParam delegate(BetaToolUseBlock call, Run run) {
        int step = run.steps.incrementAndGet();
        long started = System.currentTimeMillis();
        Map<?, ?> input = call._input().convert(Map.class);
        try {
            return switch (call.name()) {
                case SEARCH_TOOL -> runSearch(call, step, started, input, run);
                case ANALYSIS_TOOL -> runAnalysis(call, step, started, input, run);
                default -> toolError(call, "Unknown tool: " + call.name());
            };
        } catch (RuntimeException e) {
            log.warn("Delegation {} ({}) failed", step, call.name(), e);
            run.delegations.add(new Delegation(step, call.name(), String.valueOf(input), Status.FAILED,
                    null, null, System.currentTimeMillis() - started, 0));
            return toolError(call, call.name() + " failed: " + e.getMessage());
        }
    }

    private BetaContentBlockParam runSearch(BetaToolUseBlock call, int step, long started, Map<?, ?> input,
            Run run) {
        String topic = String.valueOf(input.get("topic")).strip();

        if (run.searchCalls.incrementAndGet() > limits.maxSearchDelegations()) {
            run.delegations.add(new Delegation(step, SEARCH_TOOL, topic, Status.REJECTED, null, null, 0, 0));
            return toolError(call, "Search budget used up (max " + limits.maxSearchDelegations()
                    + " searches). Work with the results you already have.");
        }

        int searchId = run.nextSearchId.incrementAndGet();
        log.info("Delegating search #{}: {}", searchId, topic);
        SearchResult result = searchAgent.search(topic);
        run.searches.put(searchId, new CompletedSearch(topic, result));
        run.specialistUsage.add(result.usage());
        run.delegations.add(new Delegation(step, SEARCH_TOOL, topic, Status.COMPLETED, searchId,
                result.sources().size(), System.currentTimeMillis() - started, result.usage().estimatedCostUsd()));

        // The coordinator receives a short summary; the full report stays here for the analysis agent.
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("search_id", searchId);
        summary.put("topic", topic);
        summary.put("sources_found", result.sources().size());
        summary.put("sources", result.sources());
        return toolResult(call, toJson(summary));
    }

    private BetaContentBlockParam runAnalysis(BetaToolUseBlock call, int step, long started, Map<?, ?> input,
            Run run) {
        String focus = String.valueOf(input.get("focus")).strip();

        if (run.analysisCalls.incrementAndGet() > limits.maxAnalysisDelegations()) {
            run.delegations.add(new Delegation(step, ANALYSIS_TOOL, focus, Status.REJECTED, null, null, 0, 0));
            return toolError(call, "Analysis budget used up (max " + limits.maxAnalysisDelegations()
                    + " analyses). Write the final answer from the analyses you already have.");
        }

        List<Integer> ids = new ArrayList<>();
        if (input.get("search_ids") instanceof Collection<?> raw) {
            raw.forEach(id -> ids.add(((Number) id).intValue()));
        }
        Collection<CompletedSearch> selected = ids.isEmpty()
                ? run.searches.values()
                : ids.stream().map(run.searches::get).filter(Objects::nonNull).toList();
        if (selected.isEmpty()) {
            run.delegations.add(new Delegation(step, ANALYSIS_TOOL, focus, Status.FAILED, null, null, 0, 0));
            return toolError(call, "No search results found for search_ids " + ids
                    + ". Run search_agent first and pass the search_id it returns.");
        }

        log.info("Delegating analysis of searches {}: {}", ids, focus);
        AnalysisResult analysis = analysisAgent.analyze(focus, merge(selected));
        run.specialistUsage.add(analysis.usage());
        run.delegations.add(new Delegation(step, ANALYSIS_TOOL, focus, Status.COMPLETED, null, null,
                System.currentTimeMillis() - started, analysis.usage().estimatedCostUsd()));
        return toolResult(call, analysis.findings());
    }

    /** Combines several searches into a single analysis input without truncating anything. */
    private static SearchResult merge(Collection<CompletedSearch> searches) {
        StringBuilder report = new StringBuilder();
        Map<String, Source> sources = new LinkedHashMap<>();
        List<String> queries = new ArrayList<>();
        for (CompletedSearch search : searches) {
            report.append("### Search on: ").append(search.topic()).append("\n")
                    .append(search.result().report()).append("\n\n");
            search.result().sources().forEach(s -> sources.putIfAbsent(s.url(), s));
            queries.addAll(search.result().queries());
        }
        return new SearchResult(report.toString().strip(), queries, List.copyOf(sources.values()),
                "end_turn", 0, Usage.NONE);
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    private static BetaContentBlockParam toolResult(BetaToolUseBlock call, String content) {
        return BetaContentBlockParam.ofToolResult(BetaToolResultBlockParam.builder()
                .toolUseId(call.id())
                .content(content)
                .build());
    }

    private static BetaContentBlockParam toolError(BetaToolUseBlock call, String message) {
        return BetaContentBlockParam.ofToolResult(BetaToolResultBlockParam.builder()
                .toolUseId(call.id())
                .content(message)
                .isError(true)
                .build());
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AgentException("Could not serialize the search summary", e);
        }
    }

    private record CompletedSearch(String topic, SearchResult result) {
    }

    /** State of one research request. Shared by parallel delegations, so thread-safe. */
    private static final class Run {
        final AtomicInteger steps = new AtomicInteger();
        final AtomicInteger nextSearchId = new AtomicInteger();
        final AtomicInteger searchCalls = new AtomicInteger();
        final AtomicInteger analysisCalls = new AtomicInteger();
        final Map<Integer, CompletedSearch> searches = new ConcurrentHashMap<>();
        final List<Delegation> delegations = new CopyOnWriteArrayList<>();
        final List<Usage> specialistUsage = new CopyOnWriteArrayList<>();
    }
}
