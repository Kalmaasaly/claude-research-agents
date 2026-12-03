package com.researchagents.agent;

import static com.researchagents.agent.TestFixtures.systemPrompt;
import static com.researchagents.agent.TestFixtures.userMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.models.beta.messages.BetaToolUnion;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.agent.TestFixtures.RequestCaptured;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SearchAgentTest {

    @Test
    void sendsTheTopicWithACappedWebSearchToolAndAReportOnlyPrompt() {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        SearchAgent agent = new SearchAgent(TestFixtures.capturingClient(captured), TestFixtures.requests(),
                TestFixtures.costs(), TestFixtures.properties());

        assertThatThrownBy(() -> agent.search("passkey adoption")).isInstanceOf(RequestCaptured.class);
        MessageCreateParams request = captured.get();

        List<BetaToolUnion> tools = request.tools().orElseThrow();
        assertThat(tools).hasSize(1);
        assertThat(tools.get(0).isWebSearchTool20250305()).isTrue();
        assertThat(tools.get(0).asWebSearchTool20250305().maxUses()).contains(10L);

        assertThat(systemPrompt(request)).contains("Do not analyze");
        assertThat(userMessage(request)).isEqualTo("passkey adoption");
        assertThat(request.model().asString()).isEqualTo("claude-haiku-4-5-20251001");
    }

    @Test
    void withWebSearchDisabledItKeepsThePromptButHasNoWayToSearch() {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        SearchAgent agent = new SearchAgent(TestFixtures.capturingClient(captured), TestFixtures.requests(),
                TestFixtures.costs(), TestFixtures.properties(5.0, false));

        assertThatThrownBy(() -> agent.search("passkey adoption")).isInstanceOf(RequestCaptured.class);
        MessageCreateParams request = captured.get();

        assertThat(request.tools().orElse(List.of())).isEmpty();
        assertThat(systemPrompt(request)).isEqualTo(SearchAgent.SYSTEM_PROMPT);
        assertThat(userMessage(request)).isEqualTo("passkey adoption");
    }
}
