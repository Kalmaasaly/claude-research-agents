package com.researchagents.agent;

import static com.researchagents.agent.TestFixtures.systemPrompt;
import static com.researchagents.agent.TestFixtures.userMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.agent.TestFixtures.RequestCaptured;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class ReportAgentTest {

    private final ObjectMapper json = new ObjectMapper();

    private MessageCreateParams requestFor(String question, String title, String synthesis) {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        ReportAgent agent = new ReportAgent(TestFixtures.capturingClient(captured), TestFixtures.requests(),
                TestFixtures.costs(), json);
        assertThatThrownBy(() -> agent.write(question, title, synthesis)).isInstanceOf(RequestCaptured.class);
        return captured.get();
    }

    @Test
    void hasNoToolsSoItCannotSearchTheWeb() {
        MessageCreateParams request = requestFor("question", "Title", "synthesis");

        assertThat(request.tools().orElse(List.of())).isEmpty();
        assertThat(systemPrompt(request)).contains("Do not search the web");
    }

    @Test
    void isToldToWriteEveryRequiredSection() {
        assertThat(systemPrompt(requestFor("question", "Title", "synthesis")))
                .contains("## Executive Summary", "## Findings", "## Conflicting Evidence",
                        "## Confidence and Limitations", "## References");
    }

    @Test
    void isToldToCiteOnlySourcesFromTheSynthesisAndNeverInventUrls() {
        assertThat(systemPrompt(requestFor("question", "Title", "synthesis")))
                .contains("Cite only sources present in the synthesis you received",
                        "Never add a source from your own knowledge",
                        "Every claim in Findings carries at least one citation number",
                        "Every reference number is used at least once",
                        "Do not invent, infer, or complete URLs");
    }

    @Test
    void receivesTheQuestionTitleAndFullSynthesisAsJson() throws Exception {
        String synthesis = "Claim supported by https://example.org/a and https://example.org/b. ".repeat(400).strip();
        String message = userMessage(requestFor("Remote or office for juniors?", "  Juniors at work  ", synthesis));

        assertThat(message).startsWith(ReportAgent.INPUT_PREFIX);
        JsonNode input = json.readTree(message.substring(ReportAgent.INPUT_PREFIX.length()));
        assertThat(input.get("researchRequest").asText()).isEqualTo("Remote or office for juniors?");
        assertThat(input.get("suggestedTitle").asText()).isEqualTo("Juniors at work");
        assertThat(input.get("synthesis").asText()).isEqualTo(synthesis);
    }

    @Test
    void rejectsAMissingSynthesisWithoutCallingTheModel() {
        AnthropicClient client = Mockito.mock(AnthropicClient.class, Mockito.RETURNS_DEEP_STUBS);
        ReportAgent agent = new ReportAgent(client, TestFixtures.requests(), TestFixtures.costs(), json);

        assertThatThrownBy(() -> agent.write("question", "Title", "  "))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("no synthesis");
        Mockito.verify(client.beta().messages(), Mockito.never()).create(Mockito.any(MessageCreateParams.class));
    }
}
