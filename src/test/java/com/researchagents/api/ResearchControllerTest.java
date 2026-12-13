package com.researchagents.api;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.researchagents.access.AccessProperties;
import com.researchagents.access.ApiKeys;
import com.researchagents.access.UsageLimiter;
import com.researchagents.agent.AgentException;
import com.researchagents.agent.IterativeResearch;
import com.researchagents.agent.ResearchCoordinator;
import com.researchagents.agent.ResearchPipeline;
import com.researchagents.agent.SearchAgent;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.Delegation;
import com.researchagents.api.dto.Evaluation;
import com.researchagents.api.dto.RefinedResult;
import com.researchagents.api.dto.ResearchPass;
import com.researchagents.api.dto.ReportValidation;
import com.researchagents.api.dto.Usage;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;
import com.researchagents.config.ResearchProperties;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ResearchController.class)
@Import({ApiKeys.class, UsageLimiter.class, ResearchTasks.class})
@EnableConfigurationProperties({AccessProperties.class, ResearchProperties.class})
@TestPropertySource(properties = {
        "access.clients[0].id=test",
        "access.clients[0].key-sha256=" + ResearchControllerTest.TEST_KEY_SHA256,
        "access.clients[0].requests-per-minute=1000",
        "access.clients[0].max-concurrent=10",
        "access.clients[0].daily-budget-usd=1000"})
class ResearchControllerTest {

    static final String TEST_KEY = "test-key";
    static final String TEST_KEY_SHA256 = "62af8704764faf8ea82fc61ce9c4c3908b6cb97d463a634e9e587d7c885db0ef";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ResearchCoordinator coordinator;

    @MockitoBean
    private IterativeResearch iterativeResearch;

    @MockitoBean
    private ResearchPipeline pipeline;

    @MockitoBean
    private SearchAgent searchAgent;

    private org.springframework.test.web.servlet.ResultActions postJson(String path, String body) throws Exception {
        return mvc.perform(post(path).header("X-API-Key", TEST_KEY).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Test
    void passesTheTrimmedQuestionToTheCoordinator() throws Exception {
        when(coordinator.research("passkeys")).thenReturn(new CoordinatedResult(
                "the answer", "end_turn", null, 3, List.of(), Usage.NONE, Usage.NONE, 1000));

        postJson("/api/v1/research", "{\"question\": \"  passkeys  \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("the answer"))
                .andExpect(jsonPath("$.coordinatorTurns").value(3));

        verify(coordinator).research("passkeys");
    }

    @Test
    void returnsTheCitationCheckOfTheReport() throws Exception {
        ReportValidation validation = new ReportValidation(false, true,
                List.of("Reference [2] is never cited."),
                List.of("Reference [2] is never cited.", "Finding 1 (\"Claim.\") has no citation."));
        when(coordinator.research("passkeys")).thenReturn(new CoordinatedResult(
                "# Report", "report_completed", validation, 4, List.of(), Usage.NONE, Usage.NONE, 1000));

        postJson("/api/v1/research", "{\"question\": \"passkeys\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.validation.passed").value(false))
                .andExpect(jsonPath("$.validation.retried").value(true))
                .andExpect(jsonPath("$.validation.problems[0]").value("Reference [2] is never cited."))
                .andExpect(jsonPath("$.validation.initialProblems.length()").value(2));
    }

    // ---------------------------------------------------------------------------------------------
    // Failure handling: the response shapes observed in live runs, one test per case documented in
    // postman/failure-handling-test-cases.md
    // ---------------------------------------------------------------------------------------------

    private static final String QUESTION = "{\"question\": \"What does the evidence say about the impact of AI "
            + "coding assistants on software developer productivity and code quality?\"}";

    /** Case 0, clean run: the first report listed a source twice; one report fix made it pass. */
    @Test
    void case0_cleanRunReturnsTheReportAndTheFixedDuplicate() throws Exception {
        ReportValidation validation = new ReportValidation(true, true, List.of(),
                List.of("Reference [20] has the same URL as reference [19]; merge them into one reference."));
        when(coordinator.research(anyString())).thenReturn(new CoordinatedResult(
                "# The Impact of AI Coding Assistants\n\n## Executive Summary\n\n...", "report_completed",
                validation, 4, List.of(), Usage.NONE, new Usage(180_484, 20_081, 14, 0.42), 139_658));

        postJson("/api/v1/research", QUESTION)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stopReason").value("report_completed"))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.startsWith("# ")))
                .andExpect(jsonPath("$.validation.passed").value(true))
                .andExpect(jsonPath("$.validation.retried").value(true))
                .andExpect(jsonPath("$.validation.problems").isEmpty())
                .andExpect(jsonPath("$.validation.initialProblems[0]")
                        .value(org.hamcrest.Matchers.containsString("has the same URL as reference [19]")))
                .andExpect(jsonPath("$.totalUsage.estimatedCostUsd").value(0.42));
    }

    /**
     * Case 1, budget ceiling of $0.05: the run stopped after the first turn with no report. It spent
     * $0.34 because 4 searches were already running in parallel when the budget was passed.
     */
    @Test
    void case1_budgetExceededStopsTheRunWithoutAReport() throws Exception {
        String answer = "The run stopped because it spent about $0.34, over the budget of $0.05 per run, before "
                + "a report was written. Retrying will usually spend it again: reduce the scope (fewer searches) "
                + "or raise research.coordinator.max-budget-usd.";
        when(coordinator.research(anyString())).thenReturn(new CoordinatedResult(
                answer, "budget_exceeded", null, 1, List.of(), Usage.NONE, new Usage(0, 0, 14, 0.34), 30_000));

        postJson("/api/v1/research", QUESTION)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stopReason").value("budget_exceeded"))
                .andExpect(jsonPath("$.validation").doesNotExist())
                .andExpect(jsonPath("$.coordinatorTurns").value(1))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString(
                        "over the budget of $0.05")))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("max-budget-usd")))
                .andExpect(jsonPath("$.totalUsage.estimatedCostUsd").value(0.34));
    }

    /**
     * Case 2, web search disabled (research.search.web-search-enabled=false): every search found 0 sources,
     * two extra searches were rejected by the search cap, and the coordinator ended with end_turn and an
     * unsourced answer from its own knowledge: HTTP 200, but no report and nothing to validate.
     */
    @Test
    void case2_withoutWebSearchTheRunEndsWithoutAReportAndAnUnsourcedAnswer() throws Exception {
        List<Delegation> delegations = new java.util.ArrayList<>();
        for (int step = 1; step <= 4; step++) {
            delegations.add(new Delegation(step, "search_agent", "topic " + step, Delegation.Status.COMPLETED,
                    step, 0, 7000, 0.0035));
        }
        delegations.add(new Delegation(5, "search_agent", "topic 5", Delegation.Status.REJECTED, null, null, 0, 0));
        delegations.add(new Delegation(6, "search_agent", "topic 6", Delegation.Status.REJECTED, null, null, 0, 0));
        String answer = "Unfortunately, I've used up my search budget and the searches didn't return any results "
                + "from credible sources.\n\nHowever, I can provide you with what I know from my training data: ...";
        when(coordinator.research(anyString())).thenReturn(new CoordinatedResult(
                answer, "end_turn", null, 3, delegations, Usage.NONE, new Usage(5605, 3335, 0, 0.0222), 21_687));

        postJson("/api/v1/research", QUESTION)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stopReason").value("end_turn"))
                .andExpect(jsonPath("$.validation").doesNotExist())
                .andExpect(jsonPath("$.delegations[0].sourcesFound").value(0))
                .andExpect(jsonPath("$.delegations[3].sourcesFound").value(0))
                .andExpect(jsonPath("$.delegations[4].status").value("REJECTED"))
                .andExpect(jsonPath("$.delegations[5].status").value("REJECTED"))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("training data")))
                .andExpect(jsonPath("$.totalUsage.webSearches").value(0))
                .andExpect(jsonPath("$.totalUsage.estimatedCostUsd").value(0.0222));
    }

    @Test
    void theFactCheckFlagOverridesTheDefaultForTheSameQuestion() throws Exception {
        when(coordinator.research("passkeys", false)).thenReturn(new CoordinatedResult(
                "# Report", "report_completed", null, 4, List.of(), Usage.NONE, Usage.NONE, 1000));

        postJson("/api/v1/research", "{\"question\": \"passkeys\", \"factCheck\": false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("# Report"))
                .andExpect(jsonPath("$.structured").doesNotExist())
                .andExpect(jsonPath("$.searchEvidence").doesNotExist());

        verify(coordinator).research("passkeys", false);
    }

    @Test
    void refineReturnsTheBestReportWithEveryPassAndItsScore() throws Exception {
        CoordinatedResult draft = new CoordinatedResult("# Draft", "report_completed", null, 5, List.of(),
                Usage.NONE, new Usage(0, 0, 4, 0.30), 1000);
        CoordinatedResult refined = new CoordinatedResult("# Refined", "report_completed", null, 5, List.of(),
                Usage.NONE, new Usage(0, 0, 3, 0.25), 1000);
        RefinedResult result = new RefinedResult("# Refined", "meets_criteria", 2, List.of(7, 9), List.of(
                new ResearchPass(1, List.of(), draft,
                        new Evaluation(false, 7, "Gaps remain.", List.of("AI code review security"), Usage.NONE)),
                new ResearchPass(2, List.of("AI code review security"), refined,
                        new Evaluation(true, 9, "Complete.", List.of(), Usage.NONE))),
                new Usage(0, 0, 7, 0.57), 90_000, "reports/report.md");
        when(iterativeResearch.research("passkeys")).thenReturn(result);

        postJson("/api/v1/research/refine", "{\"question\": \" passkeys \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("# Refined"))
                .andExpect(jsonPath("$.stopReason").value("meets_criteria"))
                .andExpect(jsonPath("$.scores[0]").value(7))
                .andExpect(jsonPath("$.scores[1]").value(9))
                .andExpect(jsonPath("$.passes[0].evaluation.meets_criteria").value(false))
                .andExpect(jsonPath("$.passes[0].evaluation.follow_up_queries[0]").value("AI code review security"))
                .andExpect(jsonPath("$.passes[1].followUpQueries[0]").value("AI code review security"))
                .andExpect(jsonPath("$.savedTo").value("reports/report.md"));
    }

    @Test
    void rejectsABlankQuestionBeforeAnyAgentRuns() throws Exception {
        for (String path : List.of("/api/v1/research", "/api/v1/research/refine", "/api/v1/research/pipeline",
                "/api/v1/search")) {
            postJson(path, "{\"question\": \"   \"}").andExpect(status().isBadRequest());
        }
        verifyNoInteractions(coordinator, iterativeResearch, pipeline, searchAgent);
    }

    @Test
    void rejectsAMissingQuestion() throws Exception {
        postJson("/api/v1/research", "{}").andExpect(status().isBadRequest());
        verifyNoInteractions(coordinator);
    }

    @Test
    void rejectsAQuestionLongerThan2000Characters() throws Exception {
        postJson("/api/v1/research", "{\"question\": \"" + "a".repeat(2001) + "\"}")
                .andExpect(status().isBadRequest());
        verifyNoInteractions(coordinator);
    }

    @Test
    void rejectsMalformedJson() throws Exception {
        postJson("/api/v1/research", "{\"question\": ").andExpect(status().isBadRequest());
    }

    @Test
    void onlyAcceptsPost() throws Exception {
        mvc.perform(get("/api/v1/research").header("X-API-Key", TEST_KEY)).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void reportsAnAgentFailureAsBadGateway() throws Exception {
        when(searchAgent.search(anyString())).thenThrow(new AgentException("no sources"));

        postJson("/api/v1/search", "{\"question\": \"passkeys\"}")
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.detail").value("no sources"));
    }
}
