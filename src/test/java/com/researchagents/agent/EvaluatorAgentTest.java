package com.researchagents.agent;

import static com.researchagents.agent.TestFixtures.systemPrompt;
import static com.researchagents.agent.TestFixtures.userMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.agent.EvaluatorAgent.Verdict;
import com.researchagents.agent.TestFixtures.RequestCaptured;
import com.researchagents.api.dto.Evaluation;
import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.Usage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class EvaluatorAgentTest {

    private static final ResearchReport REPORT = new ResearchReport("T", "S",
            List.of(new ResearchReport.Finding("Theme", "Claim.", List.of(1))), List.of(), "L",
            List.of("long-term maintainability"),
            List.of(new ResearchReport.Reference(1, "Study", "https://example.org/s", "2024-05")));

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-10T08:00:00Z"), ZoneOffset.UTC);

    private EvaluatorAgent agent(AtomicReference<MessageCreateParams> captured) {
        return new EvaluatorAgent(TestFixtures.capturingClient(captured), TestFixtures.requests(),
                TestFixtures.costs(), TestFixtures.properties(), new ObjectMapper(), clock);
    }

    @Test
    void judgesTheFourCriteriaAndOnlyJudges() {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        assertThatThrownBy(() -> agent(captured).evaluate("question", REPORT)).isInstanceOf(RequestCaptured.class);

        MessageCreateParams request = captured.get();
        assertThat(systemPrompt(request))
                .contains("Coverage", "Source diversity", "Recency", "Gaps")
                .contains("only if the score is\n8 or higher AND no fillable gaps remain")
                .contains("inherent limitation cannot be searched away", "at most 3 queries")
                .contains("Judge only: do not rewrite");
        assertThat(request.tools()).isEmpty();
        assertThat(userMessage(request)).contains("\"today\" : \"2026-12-10\"", "\"researchRequest\" : \"question\"",
                "long-term maintainability", "2024-05");
        assertThat(request.outputConfig()).isPresent();
    }

    @Test
    void aHighScoreWithFollowUpQueriesStillMeetsOnlyIfTheModelSaysSo() {
        EvaluatorAgent agent = agent(new AtomicReference<>());

        Evaluation notMet = agent.enforce(new Verdict(false, 8, "Good but gaps.", List.of("q1", "q2")), Usage.NONE);
        assertThat(notMet.meetsCriteria()).isFalse();
        assertThat(notMet.followUpQueries()).containsExactly("q1", "q2");

        Evaluation met = agent.enforce(new Verdict(true, 9, "Complete.", List.of("leftover")), Usage.NONE);
        assertThat(met.meetsCriteria()).isTrue();
        assertThat(met.followUpQueries()).isEmpty();
    }

    @Test
    void aLowScoreNeverMeetsTheCriteriaEvenIfTheModelSaysItDoes() {
        Evaluation evaluation = agent(new AtomicReference<>())
                .enforce(new Verdict(true, 6, "Lenient.", List.of("q1")), Usage.NONE);

        assertThat(evaluation.meetsCriteria()).isFalse();
        assertThat(evaluation.followUpQueries()).containsExactly("q1");
    }

    @Test
    void keepsAtMostThreeDistinctNonBlankQueriesAndClampsTheScore() {
        Evaluation evaluation = agent(new AtomicReference<>()).enforce(
                new Verdict(false, 14, "x", List.of(" a ", "a", "", "b", "c", "d")), Usage.NONE);

        assertThat(evaluation.followUpQueries()).containsExactly("a", "b", "c");
        assertThat(evaluation.score()).isEqualTo(10);
    }

    @Test
    void parsesTheStructuredVerdict() {
        Verdict verdict = agent(new AtomicReference<>()).parse("""
                {"meets_criteria": false, "score": 8, "assessment": "Thorough.",
                 "follow_up_queries": ["AI code review security"]}""", "end_turn");

        assertThat(verdict).isEqualTo(new Verdict(false, 8, "Thorough.", List.of("AI code review security")));
    }
}
