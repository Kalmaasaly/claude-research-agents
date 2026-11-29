package com.researchagents.agent;

import static com.researchagents.agent.TestFixtures.systemPrompt;
import static com.researchagents.agent.TestFixtures.userMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.models.beta.messages.BetaTool;
import com.anthropic.models.beta.messages.BetaToolUnion;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.agent.TestFixtures.RequestCaptured;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class ResearchCoordinatorTest {

    private MessageCreateParams firstRequestFor(String question) {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        ResearchCoordinator coordinator = new ResearchCoordinator(
                TestFixtures.capturingClient(captured), TestFixtures.requests(), TestFixtures.costs(),
                TestFixtures.properties(), Mockito.mock(SearchAgent.class), Mockito.mock(AnalysisAgent.class),
                new ObjectMapper());
        assertThatThrownBy(() -> coordinator.research(question)).isInstanceOf(RequestCaptured.class);
        return captured.get();
    }

    @Test
    void canOnlyDelegateToTheTwoSpecialistAgents() {
        List<BetaToolUnion> tools = firstRequestFor("Compare A, B and C").tools().orElseThrow();

        assertThat(tools).hasSize(2).allMatch(BetaToolUnion::isBetaTool);
        assertThat(tools.stream().map(t -> t.asBetaTool().name()))
                .containsExactly(ResearchCoordinator.SEARCH_TOOL, ResearchCoordinator.ANALYSIS_TOOL);
        assertThat(tools).allMatch(t -> t.asBetaTool().strict().orElse(false));
        assertThat(tools).noneMatch(BetaToolUnion::isWebSearchTool20260209);
    }

    @Test
    void statesItsRoleAndBudgetInTheSystemPrompt() {
        MessageCreateParams request = firstRequestFor("Compare A, B and C");

        assertThat(systemPrompt(request))
                .contains("research coordinator", "Never try to search the web")
                .contains("at most 4 search_agent calls and 2 analysis_agent calls");
        assertThat(userMessage(request)).isEqualTo("Compare A, B and C");
    }

    @Test
    void toolSchemasAreIdenticalOnEveryBuild() {
        BetaTool first = ResearchCoordinator.analysisTool();
        BetaTool second = ResearchCoordinator.analysisTool();

        assertThat(first.inputSchema().toString()).isEqualTo(second.inputSchema().toString());
        assertThat(first.inputSchema().required().orElseThrow()).containsExactly("focus", "search_ids");
    }
}
