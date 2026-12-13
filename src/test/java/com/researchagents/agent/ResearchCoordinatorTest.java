package com.researchagents.agent;

import static com.researchagents.agent.TestFixtures.systemPrompt;
import static com.researchagents.agent.TestFixtures.userMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.models.beta.messages.BetaTool;
import com.anthropic.models.beta.messages.BetaToolUnion;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.agent.TestFixtures.RequestCaptured;
import com.researchagents.api.dto.ResearchReport;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class ResearchCoordinatorTest {

    private MessageCreateParams firstRequestFor(String question) {
        return firstRequestFor(question, false, null);
    }

    private MessageCreateParams firstRequestFor(String question, boolean factCheck,
            ResearchCoordinator.Refinement refinement) {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        ResearchCoordinator coordinator = new ResearchCoordinator(
                TestFixtures.capturingClient(captured), TestFixtures.requests(), TestFixtures.costs(),
                TestFixtures.properties(), Mockito.mock(SearchAgent.class), Mockito.mock(AnalysisAgent.class),
                Mockito.mock(SynthesisAgent.class), Mockito.mock(ReportAgent.class),
                Mockito.mock(FactCheckAgent.class), new ObjectMapper());
        assertThatThrownBy(() -> coordinator.research(question, factCheck, refinement))
                .isInstanceOf(RequestCaptured.class);
        return captured.get();
    }

    @Test
    void withFactCheckTheSixthAgentIsRegisteredInAllThreePlaces() {
        MessageCreateParams request = firstRequestFor("Compare A, B and C", true, null);

        // 1. the tool list
        assertThat(request.tools().orElseThrow().stream().map(t -> t.asBetaTool().name()))
                .containsExactly(ResearchCoordinator.SEARCH_TOOL, ResearchCoordinator.ANALYSIS_TOOL,
                        ResearchCoordinator.SYNTHESIS_TOOL, ResearchCoordinator.REPORT_TOOL,
                        ResearchCoordinator.FACT_CHECK_TOOL);
        // 2. the roster (closed list) and 3. the workflow step and budget
        assertThat(systemPrompt(request))
                .contains("Delegate only to these agents: search_agent, analysis_agent, synthesis_agent, "
                        + "report_agent, fact_check_agent. No other agents exist.")
                .contains("6. Delegate the finished report to fact_check_agent in a single call",
                        "once per research pass, refinement passes included")
                .contains("1 report_agent call and 1 fact_check_agent call")
                .doesNotContain("The report it writes is the final");
    }

    @Test
    void withoutFactCheckTheRosterHasOnlyTheFourOriginalAgents() {
        String prompt = systemPrompt(firstRequestFor("Compare A, B and C"));

        assertThat(prompt)
                .contains("Delegate only to these agents: search_agent, analysis_agent, synthesis_agent, "
                        + "report_agent. No other agents exist.")
                .doesNotContain("fact_check_agent");
    }

    @Test
    void aRefinementPassSendsTheFollowUpQueriesButKeepsThePreviousReportInTheService() {
        ResearchReport previous = new ResearchReport("Old report", "Summary",
                List.of(new ResearchReport.Finding("T", "A very specific old claim.", List.of(1))), List.of(), "L",
                List.of("gap one"), List.of(new ResearchReport.Reference(1, "S", "https://example.org/s", "")));
        ResearchCoordinator.Refinement refinement = new ResearchCoordinator.Refinement(2,
                List.of("AI code review security", "multi-year maintainability"), previous, List.of());

        MessageCreateParams request = firstRequestFor("AI coding assistants?", true, refinement);

        assertThat(userMessage(request))
                .startsWith("Research request: AI coding assistants?")
                .contains("Refinement pass 2", "1. AI code review security", "2. multi-year maintainability")
                .contains("1 findings, 1 references")
                .doesNotContain("A very specific old claim.");
        assertThat(systemPrompt(request)).contains("Search only those follow-up queries");
    }

    @Test
    void factCheckToolSaysWhenToUseItAndWhatItCannotDo() {
        BetaTool factCheck = ResearchCoordinator.factCheckTool();

        assertThat(factCheck.inputSchema().required().orElseThrow()).containsExactly("focus");
        assertThat(factCheck.description().orElseThrow())
                .contains("once per research pass", "refinement passes included", "right after report_agent",
                        "cannot search the web", "Ends the pass");
        assertThat(ResearchCoordinator.reportTool(true).description().orElseThrow())
                .contains("Call fact_check_agent right after it.");
    }

    @Test
    void canOnlyDelegateToTheFourSpecialistAgents() {
        List<BetaToolUnion> tools = firstRequestFor("Compare A, B and C").tools().orElseThrow();

        assertThat(tools).hasSize(4).allMatch(BetaToolUnion::isBetaTool);
        assertThat(tools.stream().map(t -> t.asBetaTool().name()))
                .containsExactly(ResearchCoordinator.SEARCH_TOOL, ResearchCoordinator.ANALYSIS_TOOL,
                        ResearchCoordinator.SYNTHESIS_TOOL, ResearchCoordinator.REPORT_TOOL);
        assertThat(tools).allMatch(t -> t.asBetaTool().strict().orElse(false));
        assertThat(tools).noneMatch(BetaToolUnion::isWebSearchTool20250305);
    }

    @Test
    void statesItsRoleAndBudgetInTheSystemPrompt() {
        MessageCreateParams request = firstRequestFor("Compare A, B and C");

        assertThat(systemPrompt(request))
                .contains("research coordinator", "Never search, analyze, synthesize, check, or write the report yourself")
                .contains("Delegate the synthesis to report_agent in a single call",
                        "returned to the user exactly as written")
                .contains("one analysis per topic", "ALL completed analyses of this pass to synthesis_agent")
                .contains("at most 4 search_agent calls, 2 analysis_agent calls")
                .contains("1 synthesis_agent call and 1 report_agent call");
        assertThat(userMessage(request)).isEqualTo("Compare A, B and C");
    }

    @Test
    void toolSchemasAreIdenticalOnEveryBuild() {
        BetaTool first = ResearchCoordinator.analysisTool();
        BetaTool second = ResearchCoordinator.analysisTool();

        assertThat(first.inputSchema().toString()).isEqualTo(second.inputSchema().toString());
        assertThat(first.inputSchema().required().orElseThrow()).containsExactly("focus", "search_ids");
    }

    @Test
    void synthesisToolTakesTheAnalysisIdsAndIsUsedOncePerPass() {
        BetaTool synthesis = ResearchCoordinator.synthesisTool();

        assertThat(synthesis.inputSchema().required().orElseThrow()).containsExactly("analysis_ids");
        assertThat(synthesis.description().orElseThrow())
                .contains("once per research pass", "previous report", "cannot search the web");
        assertThat(synthesis.inputSchema().toString())
                .isEqualTo(ResearchCoordinator.synthesisTool().inputSchema().toString());
    }

    @Test
    void reportToolTakesATitleAndIsTheFinalStepWithoutFactCheck() {
        BetaTool report = ResearchCoordinator.reportTool(false);

        assertThat(report.inputSchema().required().orElseThrow()).containsExactly("title");
        assertThat(report.description().orElseThrow())
                .contains("once per research pass", "after synthesis_agent", "exactly as written", "ends the run");
    }
}
