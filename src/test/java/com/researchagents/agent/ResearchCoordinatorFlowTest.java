package com.researchagents.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaMessageParam;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTextBlock;
import com.anthropic.models.beta.messages.BetaToolUseBlock;
import com.anthropic.models.beta.messages.BetaUsage;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.api.dto.AnalysisResult;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.Delegation;
import com.researchagents.api.dto.Delegation.Status;
import com.researchagents.api.dto.FactCheckResult;
import com.researchagents.api.dto.ReportResult;
import com.researchagents.api.dto.ReportValidation;
import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.ResearchReport.Finding;
import com.researchagents.api.dto.ResearchReport.Reference;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Source;
import com.researchagents.api.dto.SynthesisResult;
import com.researchagents.api.dto.Usage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * Runs the whole coordinator loop against a scripted Claude: no network, no cost.
 * Each scripted turn is what the coordinator model "answers" on that call.
 */
class ResearchCoordinatorFlowTest {

    private static final String REPORT = """
            # Juniors at work

            ## Executive Summary
            Office time helps feedback [1].

            ## References
            1. Study A, https://example.org/a""";

    private final AnthropicClient client = mock(AnthropicClient.class, Mockito.RETURNS_DEEP_STUBS);
    private final SearchAgent searchAgent = mock(SearchAgent.class);
    private final AnalysisAgent analysisAgent = mock(AnalysisAgent.class);
    private final SynthesisAgent synthesisAgent = mock(SynthesisAgent.class);
    private final ReportAgent reportAgent = mock(ReportAgent.class);
    private final FactCheckAgent factCheckAgent = mock(FactCheckAgent.class);
    private ResearchCoordinator coordinator;

    @BeforeEach
    void setUp() {
        coordinator = new ResearchCoordinator(client, TestFixtures.requests(), TestFixtures.costs(),
                TestFixtures.properties(), searchAgent, analysisAgent, synthesisAgent, reportAgent, factCheckAgent,
                new ObjectMapper());
        when(searchAgent.search(anyString())).thenReturn(TestFixtures.searchResult(FOUND, "search report"));
        when(analysisAgent.analyze(anyString(), any()))
                .thenReturn(new AnalysisResult("claim [Study 1, https://example.org/passkeys/report-1]",
                        "end_turn", Usage.NONE));
        when(synthesisAgent.synthesize(anyString(), anyList(), any()))
                .thenReturn(new SynthesisResult("synthesis with https://example.org/a", "end_turn", Usage.NONE));
        when(reportAgent.write(anyString(), anyString(), anyString()))
                .thenReturn(new ReportResult(VALID, REPORT, "end_turn", Usage.NONE));
    }

    /** What the search returns: the source the reports cite is one of them. */
    private static final List<Source> FOUND = Stream.concat(TestFixtures.sources(2).stream(),
            Stream.of(new Source("Study A", "https://example.org/a"))).toList();

    private static final ResearchReport VALID = structured(List.of(1), "https://example.org/a");
    /** Cites [2], which is not in the references: fails validation. */
    private static final ResearchReport BROKEN = structured(List.of(2), "https://example.org/a");
    private static final String FIXED_REPORT = "# Juniors at work (fixed)";

    private static ResearchReport structured(List<Integer> citations, String url) {
        return new ResearchReport("Juniors at work", "Office time helps feedback.",
                List.of(new Finding("Mentorship", "Office time helps feedback.", citations)), List.of(),
                "Medium confidence.", List.of(new Reference(1, "Study A", url, "")));
    }

    private void scriptFullRun() {
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                turn(call("t2", "analysis_agent", Map.of("focus", "mentorship", "search_ids", List.of(1)))),
                turn(call("t3", "synthesis_agent", Map.of("analysis_ids", List.of(1)))),
                turn(call("t4", "report_agent", Map.of("title", "Juniors at work"))));
    }

    @Test
    void aValidReportIsNotSentBack() {
        scriptFullRun();

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.answer()).isEqualTo(REPORT);
        verify(reportAgent, never()).revise(anyString(), anyString(), any(), anyList());
        assertThat(result.validation()).isEqualTo(new ReportValidation(true, false, List.of(), List.of()));
    }

    @Test
    void thereIsNoValidationWhenTheRunEndsWithoutAReport() {
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                finalText("stopped early"));

        assertThat(coordinator.research("question").validation()).isNull();
    }

    @Test
    void aReportWithProblemsIsSentBackOnceWithTheProblemsAndTheFixedVersionIsReturned() {
        when(reportAgent.write(anyString(), anyString(), anyString()))
                .thenReturn(new ReportResult(BROKEN, REPORT, "end_turn", Usage.NONE));
        when(reportAgent.revise(anyString(), anyString(), any(), anyList()))
                .thenReturn(new ReportResult(VALID, FIXED_REPORT, "end_turn", Usage.NONE));
        scriptFullRun();

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.answer()).isEqualTo(FIXED_REPORT);
        assertThat(result.stopReason()).isEqualTo(ResearchCoordinator.REPORT_COMPLETED);
        verify(reportAgent, times(1)).revise(eq("question"), eq("synthesis with https://example.org/a"),
                eq(BROKEN), eq(ReportValidator.validate(BROKEN)));
        assertThat(result.delegations()).extracting(Delegation::agent)
                .containsExactly("search_agent", "analysis_agent", "synthesis_agent", "report_agent", "report_agent");
        assertThat(result.delegations().get(4).task()).isEqualTo("Fix report: 2 citation problem(s)");
        assertThat(result.validation().passed()).isTrue();
        assertThat(result.validation().retried()).isTrue();
        assertThat(result.validation().problems()).isEmpty();
        assertThat(result.validation().initialProblems()).containsExactly(
                "Finding 1 (\"Office time helps feedback.\") cites [2], which is not in the references.",
                "Reference [1] is never cited.");
    }

    @Test
    void aReportCitingAUrlNoSearchReturnedIsSentBack() {
        ResearchReport invented = structured(List.of(1), "https://example.org/invented");
        when(reportAgent.write(anyString(), anyString(), anyString()))
                .thenReturn(new ReportResult(invented, REPORT, "end_turn", Usage.NONE));
        when(reportAgent.revise(anyString(), anyString(), any(), anyList()))
                .thenReturn(new ReportResult(VALID, FIXED_REPORT, "end_turn", Usage.NONE));
        scriptFullRun();

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.answer()).isEqualTo(FIXED_REPORT);
        assertThat(result.validation().passed()).isTrue();
        assertThat(result.validation().initialProblems()).singleElement().asString()
                .contains("no web search returned", "https://example.org/invented");
    }

    @Test
    void aRefinedReportMayCiteASourceFoundInAnEarlierPass() {
        when(reportAgent.write(anyString(), anyString(), anyString())).thenReturn(new ReportResult(
                structured(List.of(1), "https://example.org/earlier"), REPORT, "end_turn", Usage.NONE));
        scriptFullRun();
        ResearchCoordinator.Refinement refinement = new ResearchCoordinator.Refinement(2, List.of("follow-up"), VALID,
                List.of("### Search on: earlier topic\nold evidence\n\nSources:\n"
                        + "- Earlier: a study: https://example.org/earlier"));

        CoordinatedResult result = coordinator.research("question", false, refinement);

        assertThat(result.validation().passed()).isTrue();
        assertThat(result.validation().retried()).isFalse();
    }

    @Test
    void ifTheRetryIsStillBrokenTheBetterVersionIsReturnedAndThereIsNoSecondRetry() {
        ResearchReport worse = new ResearchReport("T", "S", List.of(), List.of(), "L",
                List.of(new Reference(1, "Study A", "not a url", "")));
        when(reportAgent.write(anyString(), anyString(), anyString()))
                .thenReturn(new ReportResult(BROKEN, REPORT, "end_turn", Usage.NONE));
        when(reportAgent.revise(anyString(), anyString(), any(), anyList()))
                .thenReturn(new ReportResult(worse, FIXED_REPORT, "end_turn", Usage.NONE));
        scriptFullRun();

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.answer()).isEqualTo(REPORT);
        verify(reportAgent, times(1)).revise(anyString(), anyString(), any(), anyList());
        assertThat(result.validation().passed()).isFalse();
        assertThat(result.validation().retried()).isTrue();
        assertThat(result.validation().problems()).isEqualTo(ReportValidator.validate(BROKEN));
    }

    @Test
    void ifTheRetryFailsTheFirstReportIsStillReturned() {
        when(reportAgent.write(anyString(), anyString(), anyString()))
                .thenReturn(new ReportResult(BROKEN, REPORT, "end_turn", Usage.NONE));
        when(reportAgent.revise(anyString(), anyString(), any(), anyList()))
                .thenThrow(new AgentException("model overloaded"));
        scriptFullRun();

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.answer()).isEqualTo(REPORT);
        assertThat(result.stopReason()).isEqualTo(ResearchCoordinator.REPORT_COMPLETED);
        assertThat(result.delegations().get(4).status()).isEqualTo(Status.FAILED);
        assertThat(result.validation().passed()).isFalse();
        assertThat(result.validation().retried()).isTrue();
        assertThat(result.validation().problems()).hasSize(2);
    }

    @Test
    void returnsTheReportExactlyAndEndsTheRunWithoutAnotherCoordinatorTurn() {
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                turn(call("t2", "analysis_agent", Map.of("focus", "mentorship", "search_ids", List.of(1)))),
                turn(call("t3", "synthesis_agent", Map.of("analysis_ids", List.of(1)))),
                turn(call("t4", "report_agent", Map.of("title", "Juniors at work"))),
                finalText("A rewritten answer that must never be returned"));

        CoordinatedResult result = coordinator.research("Office or remote for juniors?");

        assertThat(result.answer()).isEqualTo(REPORT);
        assertThat(result.stopReason()).isEqualTo(ResearchCoordinator.REPORT_COMPLETED);
        assertThat(result.coordinatorTurns()).isEqualTo(4);
        assertThat(result.delegations()).extracting(Delegation::agent)
                .containsExactly("search_agent", "analysis_agent", "synthesis_agent", "report_agent");
        assertThat(result.delegations()).allMatch(d -> d.status() == Status.COMPLETED);
        verify(client.beta().messages(), times(4)).create(any(MessageCreateParams.class));
        verify(reportAgent).write("Office or remote for juniors?", "Juniors at work",
                "synthesis with https://example.org/a");
    }

    @Test
    void refusesToWriteTheReportBeforeThereIsASynthesis() {
        script(
                turn(call("t1", "report_agent", Map.of("title", "Too early"))),
                finalText("No report could be written."));

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.delegations()).singleElement()
                .satisfies(d -> {
                    assertThat(d.agent()).isEqualTo("report_agent");
                    assertThat(d.status()).isEqualTo(Status.FAILED);
                });
        assertThat(result.stopReason()).isEqualTo("end_turn");
        verify(reportAgent, never()).write(anyString(), anyString(), anyString());
    }

    // ---------------------------------------------------------------------------------------------
    // Budget ceiling
    // ---------------------------------------------------------------------------------------------

    private static final Usage EXPENSIVE = new Usage(1000, 100, 1, 0.60);

    private void useBudget(double maxBudgetUsd) {
        coordinator = new ResearchCoordinator(client, TestFixtures.requests(), TestFixtures.costs(),
                TestFixtures.properties(maxBudgetUsd), searchAgent, analysisAgent, synthesisAgent, reportAgent,
                factCheckAgent, new ObjectMapper());
    }

    @Test
    void stopsWithBudgetExceededAndStartsNoNewWorkOnceTheBudgetIsSpent() {
        useBudget(0.50);
        when(searchAgent.search(anyString())).thenReturn(new SearchResult("report", List.of("q"),
                TestFixtures.sources(2), "end_turn", 1, EXPENSIVE));
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                turn(call("t2", "analysis_agent", Map.of("focus", "mentorship", "search_ids", List.of(1)))));

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.stopReason()).isEqualTo(ResearchCoordinator.BUDGET_EXCEEDED);
        assertThat(result.coordinatorTurns()).isEqualTo(1);
        assertThat(result.answer()).contains("over the budget of $0.50", "narrow the question");
        assertThat(result.validation()).isNull();
        verify(analysisAgent, never()).analyze(anyString(), any());
    }

    @Test
    void aReportWrittenInTheLastAffordableTurnIsStillReturned() {
        useBudget(0.50);
        when(reportAgent.write(anyString(), anyString(), anyString()))
                .thenReturn(new ReportResult(VALID, REPORT, "end_turn", EXPENSIVE));
        scriptFullRun();

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.stopReason()).isEqualTo(ResearchCoordinator.REPORT_COMPLETED);
        assertThat(result.answer()).isEqualTo(REPORT);
        assertThat(result.totalUsage().estimatedCostUsd()).isGreaterThan(0.50);
    }

    @Test
    void aBrokenReportIsNotSentBackWhenTheBudgetIsUsedUp() {
        useBudget(0.50);
        when(reportAgent.write(anyString(), anyString(), anyString()))
                .thenReturn(new ReportResult(BROKEN, REPORT, "end_turn", EXPENSIVE));
        scriptFullRun();

        CoordinatedResult result = coordinator.research("question");

        verify(reportAgent, never()).revise(anyString(), anyString(), any(), anyList());
        assertThat(result.answer()).isEqualTo(REPORT);
        assertThat(result.validation().passed()).isFalse();
        assertThat(result.validation().retried()).isFalse();
    }

    @Test
    void aRunWithinTheBudgetIsNotAffected() {
        useBudget(0.50);
        scriptFullRun();

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.stopReason()).isEqualTo(ResearchCoordinator.REPORT_COMPLETED);
        assertThat(result.delegations()).allMatch(d -> d.status() == Status.COMPLETED);
    }

    @Test
    void keepsTheFullSynthesisForTheReportAndOnlyConfirmsItToTheCoordinator() {
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                turn(call("t2", "analysis_agent", Map.of("focus", "mentorship", "search_ids", List.of(1)))),
                turn(call("t3", "synthesis_agent", Map.of("analysis_ids", List.of(1)))),
                finalText("stopped before the report"));

        coordinator.research("question");

        ArgumentCaptor<MessageCreateParams> sent = ArgumentCaptor.forClass(MessageCreateParams.class);
        verify(client.beta().messages(), times(4)).create(sent.capture());
        String lastRequest = sent.getAllValues().get(3).toString();
        assertThat(lastRequest).contains("Synthesis complete").doesNotContain("synthesis with https://example.org/a");
        verify(synthesisAgent).synthesize(eq("question"), anyList(), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void keepsTheFullAnalysisForTheSynthesisAndOnlySummarizesItToTheCoordinator() {
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                turn(call("t2", "analysis_agent", Map.of("focus", "mentorship", "search_ids", List.of(1)))),
                finalText("stopped after the analysis"));

        coordinator.research("question");

        ArgumentCaptor<MessageCreateParams> sent = ArgumentCaptor.forClass(MessageCreateParams.class);
        verify(client.beta().messages(), times(3)).create(sent.capture());
        String lastRequest = sent.getAllValues().get(2).toString();
        assertThat(lastRequest).contains("analysis_id").contains("sources_cited")
                .doesNotContain("claim [Study 1");
    }

    @Test
    void countsEachSourceUrlOnce() {
        String findings = """
                - claim A [Study 1, https://example.org/a]
                - claim B [Study 1, https://example.org/a.] (https://example.org/b)""";

        assertThat(ResearchCoordinator.countDistinctUrls(findings)).isEqualTo(2);
        assertThat(ResearchCoordinator.countDistinctUrls("no links here")).isZero();
    }

    // ---------------------------------------------------------------------------------------------
    // Fact-check agent and refinement passes
    // ---------------------------------------------------------------------------------------------

    private static final ResearchReport CORRECTED = new ResearchReport("Juniors at work", "Summary.",
            List.of(new Finding("Mentorship", "Office time may help feedback.", List.of(1))), List.of(),
            "Medium confidence.", List.of(new Reference(1, "Study A", "https://example.org/a", "")));

    private void useFactCheck() {
        coordinator = new ResearchCoordinator(client, TestFixtures.requests(), TestFixtures.costs(),
                TestFixtures.properties(5.0, true, true), searchAgent, analysisAgent, synthesisAgent, reportAgent,
                factCheckAgent, new ObjectMapper());
    }

    private void scriptFullRunWithFactCheck() {
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                turn(call("t2", "analysis_agent", Map.of("focus", "mentorship", "search_ids", List.of(1)))),
                turn(call("t3", "synthesis_agent", Map.of("analysis_ids", List.of(1)))),
                turn(call("t4", "report_agent", Map.of("title", "Juniors at work"))),
                turn(call("t5", "fact_check_agent", Map.of("focus", "all findings"))),
                finalText("A rewritten answer that must never be returned"));
    }

    @Test
    void theFactCheckRunsAfterTheReportAndItsIssuesAreFixedByTheReportAgent() {
        useFactCheck();
        FactCheckResult.Issue issue = new FactCheckResult.Issue(1, 1, "overstated",
                "The source says office time may help feedback.");
        when(factCheckAgent.check(any(), anyList()))
                .thenReturn(new FactCheckResult(1, 0, 0, List.of(issue), false, Usage.NONE));
        when(reportAgent.correct(anyString(), anyString(), any(), anyList()))
                .thenReturn(new ReportResult(CORRECTED, FIXED_REPORT, "end_turn", Usage.NONE));
        scriptFullRunWithFactCheck();

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.answer()).isEqualTo(FIXED_REPORT);
        assertThat(result.structured()).isEqualTo(CORRECTED);
        assertThat(result.stopReason()).isEqualTo(ResearchCoordinator.REPORT_COMPLETED);
        assertThat(result.coordinatorTurns()).isEqualTo(5);
        assertThat(result.factCheck().corrected()).isTrue();
        assertThat(result.factCheck().issues()).containsExactly(issue);
        assertThat(result.delegations()).extracting(Delegation::agent).containsExactly("search_agent",
                "analysis_agent", "synthesis_agent", "report_agent", "fact_check_agent", "report_agent");
        assertThat(result.delegations().get(5).task()).isEqualTo("Correct report: 1 fact-check issue(s)");
        verify(reportAgent).correct("question", "synthesis with https://example.org/a", VALID,
                List.of(issue.describe()));
        // the fact-check receives the report and the full search evidence, with every source URL
        ArgumentCaptor<List<String>> evidence = ArgumentCaptor.captor();
        verify(factCheckAgent).check(eq(VALID), evidence.capture());
        assertThat(evidence.getValue()).singleElement().asString()
                .contains("### Search on: mentorship", "search report", "https://example.org/passkeys/report-1");
    }

    @Test
    void theReportToolTellsTheCoordinatorToCallTheFactCheckNext() {
        useFactCheck();
        when(factCheckAgent.check(any(), anyList()))
                .thenReturn(new FactCheckResult(1, 1, 0, List.of(), false, Usage.NONE));
        scriptFullRunWithFactCheck();

        CoordinatedResult result = coordinator.research("question");

        ArgumentCaptor<MessageCreateParams> sent = ArgumentCaptor.forClass(MessageCreateParams.class);
        verify(client.beta().messages(), times(5)).create(sent.capture());
        assertThat(sent.getAllValues().get(4).toString()).contains("Now call fact_check_agent");
        assertThat(result.answer()).isEqualTo(REPORT);
        assertThat(result.factCheck().corrected()).isFalse();
        verify(reportAgent, never()).correct(anyString(), anyString(), any(), anyList());
    }

    @Test
    void ifTheCoordinatorSkipsTheFactCheckTheReportIsStillTheAnswer() {
        useFactCheck();
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                turn(call("t2", "analysis_agent", Map.of("focus", "mentorship", "search_ids", List.of(1)))),
                turn(call("t3", "synthesis_agent", Map.of("analysis_ids", List.of(1)))),
                turn(call("t4", "report_agent", Map.of("title", "Juniors at work"))),
                finalText("My own summary instead"));

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.answer()).isEqualTo(REPORT);
        assertThat(result.stopReason()).isEqualTo(ResearchCoordinator.REPORT_COMPLETED);
        assertThat(result.factCheck()).isNull();
    }

    @Test
    void aCorrectionWithMoreCitationProblemsIsNotKept() {
        useFactCheck();
        when(factCheckAgent.check(any(), anyList())).thenReturn(new FactCheckResult(1, 0, 0,
                List.of(new FactCheckResult.Issue(1, 1, "contradicted", "It says the opposite.")), false, Usage.NONE));
        when(reportAgent.correct(anyString(), anyString(), any(), anyList()))
                .thenReturn(new ReportResult(BROKEN, FIXED_REPORT, "end_turn", Usage.NONE));
        scriptFullRunWithFactCheck();

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.answer()).isEqualTo(REPORT);
        assertThat(result.factCheck().corrected()).isFalse();
        assertThat(result.validation().passed()).isTrue();
    }

    @Test
    void theFactCheckToolDoesNotExistWhenFactCheckIsOff() {
        script(
                turn(call("t1", "fact_check_agent", Map.of("focus", "all"))),
                finalText("done"));

        CoordinatedResult result = coordinator.research("question");

        verify(factCheckAgent, never()).check(any(), anyList());
        assertThat(result.factCheck()).isNull();
    }

    @Test
    void aRefinementPassMergesThePreviousReportAndFactChecksAgainstAllEvidence() {
        useFactCheck();
        when(factCheckAgent.check(any(), anyList()))
                .thenReturn(new FactCheckResult(1, 1, 0, List.of(), false, Usage.NONE));
        scriptFullRunWithFactCheck();
        ResearchCoordinator.Refinement refinement = new ResearchCoordinator.Refinement(2,
                List.of("mentorship follow-up"), CORRECTED, List.of("### Search on: earlier topic\nold evidence"));

        CoordinatedResult result = coordinator.research("question", true, refinement);

        verify(synthesisAgent).synthesize(eq("question"), anyList(), eq(CORRECTED));
        ArgumentCaptor<List<String>> evidence = ArgumentCaptor.captor();
        verify(factCheckAgent).check(any(), evidence.capture());
        assertThat(evidence.getValue()).hasSize(2);
        assertThat(evidence.getValue().get(0)).contains("earlier topic");
        assertThat(result.searchEvidence()).singleElement().asString().contains("mentorship");
    }

    // ---------------------------------------------------------------------------------------------
    // Scripted coordinator turns
    // ---------------------------------------------------------------------------------------------

    private void script(BetaMessage first, BetaMessage... rest) {
        when(client.beta().messages().create(any(MessageCreateParams.class))).thenReturn(first, rest);
    }

    private static BetaMessage turn(BetaContentBlock... toolCalls) {
        return message(List.of(toolCalls), BetaStopReason.TOOL_USE);
    }

    private static BetaMessage finalText(String text) {
        BetaTextBlock textBlock = mock(BetaTextBlock.class);
        when(textBlock.text()).thenReturn(text);
        BetaContentBlock block = mock(BetaContentBlock.class);
        when(block.toolUse()).thenReturn(Optional.empty());
        when(block.text()).thenReturn(Optional.of(textBlock));
        return message(List.of(block), BetaStopReason.END_TURN);
    }

    private static BetaContentBlock call(String id, String tool, Map<String, Object> input) {
        BetaToolUseBlock use = mock(BetaToolUseBlock.class);
        when(use.id()).thenReturn(id);
        when(use.name()).thenReturn(tool);
        when(use._input()).thenReturn(JsonValue.from(input));
        BetaContentBlock block = mock(BetaContentBlock.class);
        when(block.text()).thenReturn(Optional.empty());
        when(block.toolUse()).thenReturn(Optional.of(use));
        return block;
    }

    private static BetaMessage message(List<BetaContentBlock> content, BetaStopReason stopReason) {
        BetaUsage usage = mock(BetaUsage.class);
        when(usage.inputTokens()).thenReturn(100L);
        when(usage.outputTokens()).thenReturn(10L);
        when(usage.serverToolUse()).thenReturn(Optional.empty());

        BetaMessage message = mock(BetaMessage.class);
        when(message.content()).thenReturn(content);
        when(message.stopReason()).thenReturn(Optional.of(stopReason));
        when(message.usage()).thenReturn(usage);
        when(message.toParam()).thenReturn(BetaMessageParam.ofAssistant("(tool calls)"));
        return message;
    }
}
