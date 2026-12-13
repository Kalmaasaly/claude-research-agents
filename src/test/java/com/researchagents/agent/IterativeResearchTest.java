package com.researchagents.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.Evaluation;
import com.researchagents.api.dto.RefinedResult;
import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class IterativeResearchTest {

    private final ResearchCoordinator coordinator = mock(ResearchCoordinator.class);
    private final EvaluatorAgent evaluator = mock(EvaluatorAgent.class);

    private static ResearchReport report(String title) {
        return new ResearchReport(title, "S", List.of(), List.of(), "L", List.of("gap"), List.of());
    }

    private static CoordinatedResult pass(String title, double cost) {
        ResearchReport report = report(title);
        return new CoordinatedResult("# " + title, "report_completed", null, null, 4, List.of(), Usage.NONE,
                new Usage(0, 0, 0, cost), 1000, report, List.of("evidence of " + title));
    }

    private static Evaluation evaluation(boolean meets, int score, String... queries) {
        return new Evaluation(meets, score, "assessment", List.of(queries), new Usage(0, 0, 0, 0.01));
    }

    private IterativeResearch service(int maxPasses, double maxTotalUsd, String outputDir) {
        ResearchProperties base = TestFixtures.properties();
        ResearchProperties properties = new ResearchProperties(base.model(), base.maxTokens(), base.pricing(),
                base.search(), new ResearchProperties.Coordinator(10, 4, 4, 1.00), base.factCheck(),
                new ResearchProperties.Refinement(maxPasses, 8, 3, maxTotalUsd, outputDir));
        return new IterativeResearch(coordinator, evaluator, properties);
    }

    @Test
    void stopsAfterOnePassWhenTheReportMeetsTheCriteria() {
        when(coordinator.research(eq("q"), eq(true), isNull())).thenReturn(pass("Draft", 0.30));
        when(evaluator.evaluate(eq("q"), any())).thenReturn(evaluation(true, 9));

        RefinedResult result = service(3, 3.5, "").research("q", true);

        assertThat(result.stopReason()).isEqualTo(IterativeResearch.MEETS_CRITERIA);
        assertThat(result.passes()).hasSize(1);
        assertThat(result.scores()).containsExactly(9);
        assertThat(result.answer()).isEqualTo("# Draft");
        assertThat(result.totalUsage().estimatedCostUsd()).isEqualTo(0.31);
        verify(coordinator, times(1)).research(anyString(), anyBoolean(), any());
    }

    @Test
    void refinesTheGapsWithTheFollowUpQueriesAndThePreviousReportUntilTheCriteriaAreMet() {
        when(coordinator.research(eq("q"), eq(true), isNull())).thenReturn(pass("Draft", 0.30));
        when(coordinator.research(eq("q"), eq(true), any(ResearchCoordinator.Refinement.class)))
                .thenReturn(pass("Refined", 0.20));
        when(evaluator.evaluate(eq("q"), any()))
                .thenReturn(evaluation(false, 7, "code review security", "multi-year debt"), evaluation(true, 9));

        RefinedResult result = service(3, 3.5, "").research("q", true);

        ArgumentCaptor<ResearchCoordinator.Refinement> refinement =
                ArgumentCaptor.forClass(ResearchCoordinator.Refinement.class);
        verify(coordinator, times(2)).research(eq("q"), eq(true), refinement.capture());
        assertThat(refinement.getAllValues().get(0)).isNull();
        ResearchCoordinator.Refinement second = refinement.getAllValues().get(1);
        assertThat(second.passNumber()).isEqualTo(2);
        assertThat(second.followUpQueries()).containsExactly("code review security", "multi-year debt");
        assertThat(second.previousReport().title()).isEqualTo("Draft");
        assertThat(second.priorEvidence()).containsExactly("evidence of Draft");

        assertThat(result.stopReason()).isEqualTo(IterativeResearch.MEETS_CRITERIA);
        assertThat(result.scores()).containsExactly(7, 9);
        assertThat(result.bestPass()).isEqualTo(2);
        assertThat(result.answer()).isEqualTo("# Refined");
        assertThat(result.passes().get(1).followUpQueries()).containsExactly("code review security", "multi-year debt");
    }

    @Test
    void stopsAtTheMaximumNumberOfPassesAndReturnsTheBestScoringReport() {
        when(coordinator.research(eq("q"), eq(false), isNull())).thenReturn(pass("Draft", 0.30));
        when(coordinator.research(eq("q"), eq(false), any(ResearchCoordinator.Refinement.class)))
                .thenReturn(pass("Second", 0.20), pass("Third", 0.20));
        when(evaluator.evaluate(eq("q"), any()))
                .thenReturn(evaluation(false, 7, "a"), evaluation(false, 8, "b"), evaluation(false, 7, "c"));

        RefinedResult result = service(3, 3.5, "").research("q", false);

        assertThat(result.stopReason()).isEqualTo(IterativeResearch.MAX_PASSES);
        assertThat(result.scores()).containsExactly(7, 8, 7);
        assertThat(result.bestPass()).isEqualTo(2);
        assertThat(result.answer()).isEqualTo("# Second");
    }

    @Test
    void stopsWhenTheEvaluatorHasNothingLeftToSearch() {
        when(coordinator.research(eq("q"), eq(true), isNull())).thenReturn(pass("Draft", 0.30));
        when(evaluator.evaluate(eq("q"), any())).thenReturn(evaluation(false, 7));

        RefinedResult result = service(3, 3.5, "").research("q", true);

        assertThat(result.stopReason()).isEqualTo(IterativeResearch.NO_FOLLOW_UP_QUERIES);
        verify(coordinator, never()).research(anyString(), anyBoolean(), any(ResearchCoordinator.Refinement.class));
    }

    @Test
    void doesNotStartAPassThatCouldPassTheTotalBudget() {
        when(coordinator.research(eq("q"), eq(true), isNull())).thenReturn(pass("Draft", 0.60));
        when(evaluator.evaluate(eq("q"), any())).thenReturn(evaluation(false, 6, "gap query"));

        // spent 0.61; one more pass may cost up to 1.00; ceiling 1.50
        RefinedResult result = service(3, 1.50, "").research("q", true);

        assertThat(result.stopReason()).isEqualTo(IterativeResearch.BUDGET);
        assertThat(result.passes()).hasSize(1);
        verify(coordinator, never()).research(anyString(), anyBoolean(), any(ResearchCoordinator.Refinement.class));
    }

    @Test
    void aFailedRefinementPassReturnsTheBestEarlierReportInsteadOfAnError() {
        when(coordinator.research(eq("q"), eq(true), isNull())).thenReturn(pass("Draft", 0.30));
        when(coordinator.research(eq("q"), eq(true), any(ResearchCoordinator.Refinement.class)))
                .thenReturn(pass("Second", 0.50))
                .thenThrow(new IllegalStateException("credit balance is too low"));
        when(evaluator.evaluate(eq("q"), any()))
                .thenReturn(evaluation(false, 7, "a"), evaluation(false, 6, "b"));

        RefinedResult result = service(3, 3.5, "").research("q", true);

        assertThat(result.stopReason()).isEqualTo(IterativeResearch.REFINEMENT_FAILED);
        assertThat(result.passes()).hasSize(2);
        assertThat(result.scores()).containsExactly(7, 6);
        assertThat(result.bestPass()).isEqualTo(1);
        assertThat(result.answer()).isEqualTo("# Draft");
        assertThat(result.totalUsage().estimatedCostUsd()).isEqualTo(0.82);
    }

    @Test
    void aRefinementPassWithoutAReportKeepsTheEarlierReport() {
        CoordinatedResult noReport = new CoordinatedResult("stopped", "budget_exceeded", null, 1, List.of(),
                Usage.NONE, new Usage(0, 0, 0, 0.5), 1000);
        when(coordinator.research(eq("q"), eq(true), isNull())).thenReturn(pass("Draft", 0.30));
        when(coordinator.research(eq("q"), eq(true), any(ResearchCoordinator.Refinement.class))).thenReturn(noReport);
        when(evaluator.evaluate(eq("q"), any())).thenReturn(evaluation(false, 7, "gap"));

        RefinedResult result = service(3, 3.5, "").research("q", true);

        assertThat(result.stopReason()).isEqualTo(IterativeResearch.NO_REPORT);
        assertThat(result.answer()).isEqualTo("# Draft");
        assertThat(result.bestPass()).isEqualTo(1);
    }

    @Test
    void aFailedEvaluationStillReturnsTheReport() {
        when(coordinator.research(eq("q"), eq(true), isNull())).thenReturn(pass("Draft", 0.30));
        when(evaluator.evaluate(eq("q"), any())).thenThrow(new AgentException("overloaded"));

        RefinedResult result = service(3, 3.5, "").research("q", true);

        assertThat(result.stopReason()).isEqualTo(IterativeResearch.EVALUATION_FAILED);
        assertThat(result.answer()).isEqualTo("# Draft");
        assertThat(result.scores()).isEmpty();
    }

    @Test
    void savesTheReturnedReportAsMarkdown(@TempDir Path dir) throws Exception {
        when(coordinator.research(eq("q"), eq(true), isNull())).thenReturn(pass("Draft", 0.30));
        when(evaluator.evaluate(eq("q"), any())).thenReturn(evaluation(true, 9));

        RefinedResult result = service(3, 3.5, dir.toString()).research("q", true);

        assertThat(result.savedTo()).endsWith(".md");
        assertThat(Files.readString(Path.of(result.savedTo()))).startsWith("# Draft");
    }
}
