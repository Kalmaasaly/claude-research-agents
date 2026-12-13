package com.researchagents.agent;

import static com.researchagents.agent.TestFixtures.systemPrompt;
import static com.researchagents.agent.TestFixtures.userMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.agent.TestFixtures.RequestCaptured;
import com.researchagents.api.dto.FactCheckResult;
import com.researchagents.api.dto.FactCheckResult.Issue;
import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.ResearchReport.Finding;
import com.researchagents.api.dto.ResearchReport.Reference;
import com.researchagents.api.dto.Usage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class FactCheckAgentTest {

    private static final ResearchReport REPORT = new ResearchReport("T", "S",
            List.of(new Finding("A", "Developers are 55% faster.", List.of(1)),
                    new Finding("B", "Bugs rise by 41%.", List.of(2))),
            List.of(), "L",
            List.of(new Reference(1, "Study 1", "https://example.org/1", ""),
                    new Reference(2, "Study 2", "https://example.org/2", "")));

    @Test
    void sendsTheFindingsReferencesAndEvidenceWithNoTools() {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        FactCheckAgent agent = new FactCheckAgent(TestFixtures.capturingClient(captured), TestFixtures.requests(),
                TestFixtures.costs(), new ObjectMapper());

        assertThatThrownBy(() -> agent.check(REPORT, List.of("### Search on: speed\nStudy 1 https://example.org/1")))
                .isInstanceOf(RequestCaptured.class);

        MessageCreateParams request = captured.get();
        assertThat(request.tools()).isEmpty();
        assertThat(userMessage(request)).contains("Developers are 55% faster.", "https://example.org/2",
                "### Search on: speed");
        assertThat(systemPrompt(request))
                .contains("missing detail is NOT a", "never whether the claim is true in the world")
                .contains("Keep the citation number on every issue", "return zero counts and no issues, and stop");
    }

    @Test
    void withoutEvidenceOrFindingsItStopsWithoutCallingTheModel() {
        FactCheckAgent agent = new FactCheckAgent(TestFixtures.capturingClient(new AtomicReference<>()),
                TestFixtures.requests(), TestFixtures.costs(), new ObjectMapper());

        assertThat(agent.check(REPORT, List.of()).claimsChecked()).isZero();
        assertThat(agent.check(new ResearchReport("T", "S", List.of(), List.of(), "L", List.of()),
                List.of("evidence")).issues()).isEmpty();
    }

    @Test
    void keepsOnlyIssuesThatPointAtARealFindingAndItsOwnCitation() {
        FactCheckAgent.Raw raw = new FactCheckAgent.Raw(2, 0, 0, List.of(
                new Issue(1, 1, "overstated", "Source says up to 55% on one task."),
                new Issue(1, 2, "contradicted", "Finding 1 does not cite [2]."),
                new Issue(9, 1, "contradicted", "No finding 9."),
                new Issue(2, 2, "supported", "Not an issue."),
                new Issue(1, 1, "overstated", "Source says up to 55% on one task.")));

        FactCheckResult result = FactCheckAgent.toResult(raw, REPORT, Usage.NONE);

        assertThat(result.issues()).containsExactly(new Issue(1, 1, "overstated", "Source says up to 55% on one task."));
        assertThat(result.issues().get(0).describe())
                .isEqualTo("Finding 1, citation [1]: overstated. Source says up to 55% on one task.");
    }
}
