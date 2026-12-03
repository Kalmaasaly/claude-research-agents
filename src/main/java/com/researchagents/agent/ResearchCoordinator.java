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
import com.researchagents.api.dto.ReportResult;
import com.researchagents.api.dto.ReportValidation;
import com.researchagents.api.dto.Source;
import com.researchagents.api.dto.SynthesisResult;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Coordinator strategy: Claude plans the research and delegates it.
 *
 * <p>The coordinator model has exactly four tools: {@code search_agent}, {@code analysis_agent},
 * {@code synthesis_agent} and {@code report_agent}. It has no web search of its own. It decides
 * how to split the request, which searches to run and what to analyze; the synthesis agent combines
 * the analyses and resolves conflicts; the report agent writes the final cited report.
 * This class runs the tool loop:
 * <ul>
 *   <li>tool calls requested in the same turn run in parallel;</li>
 *   <li>full search results stay here and reach the analysis agent unchanged, selected by
 *       {@code search_id}; the coordinator only sees a short summary of each search;</li>
 *   <li>full analyses stay here too and reach the synthesis agent unchanged, selected by
 *       {@code analysis_id}; the coordinator only sees a short summary of each analysis, so its
 *       context does not grow with every analysis text;</li>
 *   <li>the full synthesis stays here too and reaches the report agent unchanged;</li>
 *   <li>the synthesis and report agents run at most once per request;</li>
 *   <li>the report's citations are checked by {@link ReportValidator}; a report with problems is
 *       sent back to the report agent once to fix them, and the better version is kept;</li>
 *   <li>the run ends as soon as the report is written, and the report is returned exactly as
 *       the report agent wrote it, so the coordinator cannot rewrite it;</li>
 *   <li>turns and delegations are capped by {@code research.coordinator.*};</li>
 *   <li>the estimated cost is capped by {@code max-budget-usd}: once it is passed, no new delegation
 *       starts and the run ends with {@code budget_exceeded} (unless the report was just written).</li>
 * </ul>
 */
@Service
public class ResearchCoordinator {

    private static final Logger log = LoggerFactory.getLogger(ResearchCoordinator.class);

    static final String SEARCH_TOOL = "search_agent";
    static final String ANALYSIS_TOOL = "analysis_agent";
    static final String SYNTHESIS_TOOL = "synthesis_agent";
    static final String REPORT_TOOL = "report_agent";

    /** The synthesis agent combines all analyses, so it runs once per request. */
    static final int MAX_SYNTHESIS_DELEGATIONS = 1;
    /** The report is the final output, so it is written once per request. */
    static final int MAX_REPORT_DELEGATIONS = 1;

    /** Stop reason when the run ended because the report agent finished the report. */
    static final String REPORT_COMPLETED = "report_completed";
    /** Stop reason when the run spent more than {@code research.coordinator.max-budget-usd}. */
    static final String BUDGET_EXCEEDED = "budget_exceeded";

    static final String SYSTEM_PROMPT = """
            You are a research coordinator managing a team of specialist agents.

            When you receive a research request:
            1. Break it into focused subtasks.
            2. Delegate each search subtask to search_agent, one topic per call.
               Searches that do not depend on each other can be requested in the same turn;
               they run in parallel.
            3. Delegate each search result set to analysis_agent, one analysis per topic,
               passing the search_id it should analyze. Independent analyses can be
               requested in the same turn.
            4. Delegate ALL completed analyses to synthesis_agent in a single call,
               passing every analysis_id. The full analyses reach it unchanged.
            5. Delegate the synthesis to report_agent in a single call. The full synthesis,
               with all source URLs, reaches it unchanged. The report it writes is the final
               answer and is returned to the user exactly as written.

            Never search, analyze, synthesize, or write the report yourself - you have no
            tool for that. Your job is delegation and assembly.

            Budget for this request: at most %d search_agent calls, %d analysis_agent calls,
            1 synthesis_agent call and 1 report_agent call.""";

    private final AnthropicClient client;
    private final ClaudeRequestFactory requests;
    private final CostCalculator costs;
    private final ResearchProperties.Coordinator limits;
    private final SearchAgent searchAgent;
    private final AnalysisAgent analysisAgent;
    private final SynthesisAgent synthesisAgent;
    private final ReportAgent reportAgent;
    private final ObjectMapper json;

    public ResearchCoordinator(AnthropicClient client, ClaudeRequestFactory requests, CostCalculator costs,
            ResearchProperties properties, SearchAgent searchAgent, AnalysisAgent analysisAgent,
            SynthesisAgent synthesisAgent, ReportAgent reportAgent, ObjectMapper json) {
        this.client = client;
        this.requests = requests;
        this.costs = costs;
        this.limits = properties.coordinator();
        this.searchAgent = searchAgent;
        this.analysisAgent = analysisAgent;
        this.synthesisAgent = synthesisAgent;
        this.reportAgent = reportAgent;
        this.json = json;
    }

    public CoordinatedResult research(String question) {
        long started = System.currentTimeMillis();
        Run run = new Run(question);

        MessageCreateParams.Builder request = requests
                .newRequest(SYSTEM_PROMPT.formatted(limits.maxSearchDelegations(), limits.maxAnalysisDelegations()))
                .addTool(searchTool())
                .addTool(analysisTool())
                .addTool(synthesisTool())
                .addTool(reportTool())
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
                run.coordinatorCostUsd = coordinatorUsage.estimatedCostUsd();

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

                // The budget is checked before any new delegation starts.
                if (isOverBudget(run)) {
                    stopReason = BUDGET_EXCEEDED;
                    break;
                }

                // Keep the coordinator's turn, run every delegation it requested in parallel,
                // and return all tool results in a single user message.
                request.addMessage(response);
                List<CompletableFuture<BetaContentBlockParam>> results = toolCalls.stream()
                        .map(call -> CompletableFuture.supplyAsync(() -> delegate(call, run), executor))
                        .toList();
                List<BetaContentBlockParam> toolResults = results.stream().map(CompletableFuture::join).toList();

                // The report is the final answer. End the run here and return it exactly as the
                // report agent wrote it: no extra coordinator turn, no chance to rewrite it.
                String report = run.report.get();
                if (report != null) {
                    answer = report;
                    stopReason = REPORT_COMPLETED;
                    break;
                }
                if (isOverBudget(run)) {
                    stopReason = BUDGET_EXCEEDED;
                    break;
                }
                request.addUserMessageOfContentBlockParams(toolResults);
            }
        }

        if (answer.isEmpty() && "max_turns".equals(stopReason)) {
            answer = "The coordinator reached the limit of " + limits.maxTurns()
                    + " turns before writing a final answer.";
        }
        if (BUDGET_EXCEEDED.equals(stopReason)) {
            answer = "The run stopped because it spent about $" + String.format(Locale.ROOT, "%.2f", run.spentUsd())
                    + ", over the budget of $" + String.format(Locale.ROOT, "%.2f", limits.maxBudgetUsd())
                    + " per run, before a report was written. Retrying will usually spend it again: reduce the "
                    + "scope (fewer searches) or raise research.coordinator.max-budget-usd.";
            log.warn("Run stopped: budget exceeded (spent ${}, budget ${})", run.spentUsd(), limits.maxBudgetUsd());
        }

        Usage totalUsage = run.specialistUsage.stream().reduce(coordinatorUsage, Usage::plus);
        List<Delegation> delegations = run.delegations.stream()
                .sorted(Comparator.comparingInt(Delegation::step))
                .toList();

        return new CoordinatedResult(answer, stopReason, run.validation.get(), turns, delegations,
                coordinatorUsage, totalUsage, System.currentTimeMillis() - started);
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
                .description("Delegates to the analysis agent, which reads the full results of ONE search "
                        + "on ONE topic and extracts the key claims with their sources, points where sources "
                        + "disagree, and gaps. Use once per search result set. It cannot search the web. "
                        + "Returns an analysis_id and a short summary; the full analysis stays with the "
                        + "service and reaches synthesis_agent unchanged.")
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

    static BetaTool synthesisTool() {
        return BetaTool.builder()
                .name(SYNTHESIS_TOOL)
                .description("Delegates to the synthesis agent, which combines multiple analyses into one "
                        + "unified picture, resolves conflicts between sources, gives a confidence level for "
                        + "each conclusion and keeps every open gap. Use exactly once, after all analyses are "
                        + "complete. It cannot search the web. Returns the synthesis text.")
                .inputSchema(objectSchema(
                        ordered("analysis_ids", ordered(
                                "type", "array",
                                "items", ordered("type", "integer"),
                                "description", "Ids of ALL completed analyses to combine")),
                        List.of("analysis_ids")))
                .strict(true)
                .build();
    }

    static BetaTool reportTool() {
        return BetaTool.builder()
                .name(REPORT_TOOL)
                .description("Delegates to the report agent, which turns the completed synthesis into a "
                        + "polished research report in Markdown: executive summary, findings with numbered "
                        + "citations, conflicting evidence, confidence and limitations, and references with "
                        + "URLs. Use exactly once, as the final step, after synthesis_agent. It cannot search "
                        + "the web. Its report is returned to the user exactly as written and ends the run.")
                .inputSchema(objectSchema(
                        ordered("title", ordered(
                                "type", "string",
                                "description", "A short, descriptive title for the report")),
                        List.of("title")))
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
        if (isOverBudget(run)) {
            run.delegations.add(new Delegation(step, call.name(), String.valueOf(input), Status.REJECTED,
                    null, null, 0, 0));
            return toolError(call, "Budget used up (spent about $" + String.format(Locale.ROOT, "%.2f",
                    run.spentUsd()) + " of $" + String.format(Locale.ROOT, "%.2f", limits.maxBudgetUsd())
                    + "). Do not delegate any more work.");
        }
        try {
            return switch (call.name()) {
                case SEARCH_TOOL -> runSearch(call, step, started, input, run);
                case ANALYSIS_TOOL -> runAnalysis(call, step, started, input, run);
                case SYNTHESIS_TOOL -> runSynthesis(call, step, started, input, run);
                case REPORT_TOOL -> runReport(call, step, started, input, run);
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
                    + " analyses). Send the analyses you already have to synthesis_agent.");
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
        int analysisId = run.nextAnalysisId.incrementAndGet();
        run.analyses.put(analysisId, new SynthesisAgent.Analysis(focus, analysis.findings()));
        run.specialistUsage.add(analysis.usage());
        run.delegations.add(new Delegation(step, ANALYSIS_TOOL, focus, Status.COMPLETED, null, null,
                System.currentTimeMillis() - started, analysis.usage().estimatedCostUsd()));

        // The coordinator receives a short summary; the full analysis stays here for the synthesis agent.
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("analysis_id", analysisId);
        summary.put("focus", focus);
        summary.put("sources_cited", countDistinctUrls(analysis.findings()));
        summary.put("characters", analysis.findings().length());
        return toolResult(call, toJson(summary));
    }

    private BetaContentBlockParam runSynthesis(BetaToolUseBlock call, int step, long started, Map<?, ?> input,
            Run run) {
        List<Integer> ids = new ArrayList<>();
        if (input.get("analysis_ids") instanceof Collection<?> raw) {
            raw.forEach(id -> ids.add(((Number) id).intValue()));
        }
        String task = "Synthesize analyses " + ids;

        if (run.synthesisCalls.incrementAndGet() > MAX_SYNTHESIS_DELEGATIONS) {
            run.delegations.add(new Delegation(step, SYNTHESIS_TOOL, task, Status.REJECTED, null, null, 0, 0));
            return toolError(call, "The synthesis agent already ran for this request. "
                    + "Present that synthesis as the final answer.");
        }

        // An empty list means every analysis; otherwise keep the order the coordinator gave.
        List<SynthesisAgent.Analysis> selected = ids.isEmpty()
                ? run.analyses.entrySet().stream()
                        .sorted(Map.Entry.comparingByKey())
                        .map(Map.Entry::getValue)
                        .toList()
                : ids.stream().map(run.analyses::get).filter(Objects::nonNull).toList();
        if (selected.isEmpty()) {
            run.delegations.add(new Delegation(step, SYNTHESIS_TOOL, task, Status.FAILED, null, null, 0, 0));
            run.synthesisCalls.decrementAndGet();
            return toolError(call, "No analyses found for analysis_ids " + ids
                    + ". Run analysis_agent first and pass the analysis_id it returns.");
        }

        log.info("Delegating synthesis of {} analyses", selected.size());
        SynthesisResult synthesis;
        try {
            synthesis = synthesisAgent.synthesize(run.question, selected);
        } catch (RuntimeException e) {
            run.synthesisCalls.decrementAndGet(); // a failed synthesis may be retried
            throw e;
        }
        run.synthesis.set(synthesis.synthesis());
        run.specialistUsage.add(synthesis.usage());
        run.delegations.add(new Delegation(step, SYNTHESIS_TOOL, task, Status.COMPLETED, null, null,
                System.currentTimeMillis() - started, synthesis.usage().estimatedCostUsd()));
        // The full synthesis stays here for the report agent; the coordinator only needs to know it is done.
        return toolResult(call, "Synthesis complete (" + selected.size() + " analyses combined). "
                + "Now call report_agent to write the final report.");
    }

    private BetaContentBlockParam runReport(BetaToolUseBlock call, int step, long started, Map<?, ?> input,
            Run run) {
        String title = String.valueOf(input.get("title")).strip();
        String task = "Write report: " + title;

        String synthesis = run.synthesis.get();
        if (synthesis == null) {
            run.delegations.add(new Delegation(step, REPORT_TOOL, task, Status.FAILED, null, null, 0, 0));
            return toolError(call, "There is no synthesis yet. Run synthesis_agent first, then report_agent.");
        }
        if (run.reportCalls.incrementAndGet() > MAX_REPORT_DELEGATIONS) {
            run.delegations.add(new Delegation(step, REPORT_TOOL, task, Status.REJECTED, null, null, 0, 0));
            return toolError(call, "The report agent already ran for this request.");
        }

        log.info("Delegating the report: {}", title);
        ReportResult report;
        try {
            report = reportAgent.write(run.question, title, synthesis);
        } catch (RuntimeException e) {
            run.reportCalls.decrementAndGet(); // a failed report may be retried
            throw e;
        }
        run.specialistUsage.add(report.usage());
        run.delegations.add(new Delegation(step, REPORT_TOOL, task, Status.COMPLETED, null, null,
                System.currentTimeMillis() - started, report.usage().estimatedCostUsd()));

        // Check the citations in code. A report with problems gets one chance to fix them.
        List<String> initialProblems = ReportValidator.validate(report.structured());
        List<String> problems = initialProblems;
        boolean retried = false;
        if (!problems.isEmpty() && isOverBudget(run)) {
            log.warn("The report has {} problem(s) but the budget is used up; returning it without a fix: {}",
                    problems.size(), problems);
        } else if (!problems.isEmpty()) {
            log.warn("The report failed validation with {} problem(s); asking the report agent to fix them: {}",
                    problems.size(), problems);
            retried = true;
            long retryStarted = System.currentTimeMillis();
            String retryTask = "Fix report: " + problems.size() + " citation problem(s)";
            try {
                ReportResult revised = reportAgent.revise(run.question, synthesis, report.structured(), problems);
                run.specialistUsage.add(revised.usage());
                run.delegations.add(new Delegation(step, REPORT_TOOL, retryTask, Status.COMPLETED, null, null,
                        System.currentTimeMillis() - retryStarted, revised.usage().estimatedCostUsd()));
                List<String> revisedProblems = ReportValidator.validate(revised.structured());
                // Keep the better version, so a bad retry cannot make the answer worse.
                if (revisedProblems.size() <= problems.size()) {
                    report = revised;
                    problems = revisedProblems;
                }
            } catch (RuntimeException e) {
                log.warn("The report revision failed; returning the first report: {}", e.getMessage());
                run.delegations.add(new Delegation(step, REPORT_TOOL, retryTask, Status.FAILED, null, null,
                        System.currentTimeMillis() - retryStarted, 0));
            }
            if (!problems.isEmpty()) {
                log.warn("The returned report still has {} problem(s): {}", problems.size(), problems);
            }
        }
        run.validation.set(new ReportValidation(problems.isEmpty(), retried, problems, initialProblems));
        run.report.set(report.report());
        return toolResult(call, "Report complete.");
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

    private static final Pattern URL = Pattern.compile("https?://[^\\s)\\]>\"'`]+");

    /** Number of different source URLs mentioned in a text. */
    static int countDistinctUrls(String text) {
        Set<String> urls = new HashSet<>();
        Matcher matcher = URL.matcher(text);
        while (matcher.find()) {
            urls.add(matcher.group().replaceAll("[.,;:]+$", ""));
        }
        return urls.size();
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AgentException("Could not serialize a tool result summary", e);
        }
    }

    private record CompletedSearch(String topic, SearchResult result) {
    }

    /** State of one research request. Shared by parallel delegations, so thread-safe. */
    private static final class Run {
        final String question;
        final AtomicInteger steps = new AtomicInteger();
        final AtomicInteger nextSearchId = new AtomicInteger();
        final AtomicInteger nextAnalysisId = new AtomicInteger();
        final AtomicInteger searchCalls = new AtomicInteger();
        final AtomicInteger analysisCalls = new AtomicInteger();
        final AtomicInteger synthesisCalls = new AtomicInteger();
        final AtomicInteger reportCalls = new AtomicInteger();
        final AtomicReference<String> synthesis = new AtomicReference<>();
        final AtomicReference<String> report = new AtomicReference<>();
        final AtomicReference<ReportValidation> validation = new AtomicReference<>();
        final Map<Integer, CompletedSearch> searches = new ConcurrentHashMap<>();
        final Map<Integer, SynthesisAgent.Analysis> analyses = new ConcurrentHashMap<>();
        final List<Delegation> delegations = new CopyOnWriteArrayList<>();
        final List<Usage> specialistUsage = new CopyOnWriteArrayList<>();

        /** Cost of the coordinator's own model calls so far; written only by the coordinator loop. */
        volatile double coordinatorCostUsd;

        Run(String question) {
            this.question = question;
        }

        /** Estimated cost of the run so far: coordinator plus every specialist. */
        double spentUsd() {
            return Usage.roundUsd(coordinatorCostUsd
                    + specialistUsage.stream().mapToDouble(Usage::estimatedCostUsd).sum());
        }
    }

    private boolean isOverBudget(Run run) {
        return run.spentUsd() > limits.maxBudgetUsd();
    }
}
