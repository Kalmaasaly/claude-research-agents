package com.researchagents.agent;

import static com.researchagents.agent.TestFixtures.systemPrompt;
import static com.researchagents.agent.TestFixtures.userMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.agent.SynthesisAgent.Analysis;
import com.researchagents.agent.TestFixtures.RequestCaptured;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class SynthesisAgentTest {

    private final ObjectMapper json = new ObjectMapper();

    private MessageCreateParams requestFor(String question, List<Analysis> analyses) {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        SynthesisAgent agent = new SynthesisAgent(TestFixtures.capturingClient(captured), TestFixtures.requests(),
                TestFixtures.costs(), json);
        assertThatThrownBy(() -> agent.synthesize(question, analyses)).isInstanceOf(RequestCaptured.class);
        return captured.get();
    }

    private static List<Analysis> analyses(int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(i -> new Analysis("topic " + i, "Claims, disagreements and gaps for topic " + i))
                .toList();
    }

    @Test
    void hasNoToolsSoItCannotSearchTheWeb() {
        MessageCreateParams request = requestFor("question", analyses(2));

        assertThat(request.tools().orElse(List.of())).isEmpty();
        assertThat(systemPrompt(request)).contains("Do not search the web");
    }

    @Test
    void isToldHowToResolveConflictsAndKeepGaps() {
        assertThat(systemPrompt(requestFor("question", analyses(2))))
                .contains("research synthesis agent")
                .contains("corroborated by multiple independent sources", "more recent sources",
                        "primary sources over secondary reporting")
                .contains("Never split the", "average competing numbers")
                .contains("confidence level (high, medium, low)")
                .contains("Do not let gaps disappear");
    }

    @Test
    void receivesTheQuestionAndEveryAnalysisAsJson() throws Exception {
        String message = userMessage(requestFor("Remote or office for juniors?", analyses(3)));

        assertThat(message).startsWith(SynthesisAgent.INPUT_PREFIX);
        JsonNode input = json.readTree(message.substring(SynthesisAgent.INPUT_PREFIX.length()));
        assertThat(input.get("researchRequest").asText()).isEqualTo("Remote or office for juniors?");
        assertThat(input.get("analyses")).hasSize(3);
        assertThat(input.get("analyses").get(1).get("focus").asText()).isEqualTo("topic 2");
    }

    @Test
    void receivesLongAnalysesWithoutTruncation() {
        String longFindings = "Claim supported by [1] and [2]. ".repeat(500).strip();
        String message = userMessage(requestFor("question",
                List.of(new Analysis("a", longFindings), new Analysis("b", longFindings))));

        assertThat(message).contains(longFindings);
    }

    @Test
    void rejectsAnEmptyListWithoutCallingTheModel() {
        AnthropicClient client = Mockito.mock(AnthropicClient.class, Mockito.RETURNS_DEEP_STUBS);
        SynthesisAgent agent = new SynthesisAgent(client, TestFixtures.requests(), TestFixtures.costs(), json);

        assertThatThrownBy(() -> agent.synthesize("question", List.of()))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("no analyses");
        Mockito.verify(client.beta().messages(), Mockito.never()).create(Mockito.any(MessageCreateParams.class));
    }
}
