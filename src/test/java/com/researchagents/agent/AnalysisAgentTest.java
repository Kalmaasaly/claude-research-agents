package com.researchagents.agent;

import static com.researchagents.agent.TestFixtures.searchResult;
import static com.researchagents.agent.TestFixtures.sources;
import static com.researchagents.agent.TestFixtures.systemPrompt;
import static com.researchagents.agent.TestFixtures.userMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.agent.TestFixtures.RequestCaptured;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Source;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class AnalysisAgentTest {

    private final ObjectMapper json = new ObjectMapper();

    private MessageCreateParams requestFor(String topic, SearchResult search) {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        AnalysisAgent agent = new AnalysisAgent(TestFixtures.capturingClient(captured), TestFixtures.requests(),
                TestFixtures.costs(), json);
        assertThatThrownBy(() -> agent.analyze(topic, search)).isInstanceOf(RequestCaptured.class);
        return captured.get();
    }

    @Test
    void hasNoToolsSoItCannotSearchTheWeb() {
        MessageCreateParams request = requestFor("passkeys", searchResult(sources(3), "report"));

        assertThat(request.tools().orElse(List.of())).isEmpty();
        assertThat(systemPrompt(request)).contains("Do not search the web");
    }

    @Test
    void isAskedToBeCompleteButCompact() {
        assertThat(AnalysisAgent.SYSTEM_PROMPT)
                .contains("Be complete but compact")
                .contains("shares a context window with every other analysis downstream");
    }

    @Test
    void receivesTheSearchOutputAsStructuredJson() throws Exception {
        List<Source> sources = sources(5);
        String message = userMessage(requestFor("passkeys", searchResult(sources, "the report")));

        assertThat(message).startsWith(AnalysisAgent.INPUT_PREFIX);
        JsonNode input = json.readTree(message.substring(AnalysisAgent.INPUT_PREFIX.length()));
        assertThat(input.get("topic").asText()).isEqualTo("passkeys");
        assertThat(input.get("sources")).hasSize(5);
        assertThat(input.get("sources").get(0).get("url").asText()).isEqualTo(sources.get(0).url());
        assertThat(input.get("searchReport").asText()).isEqualTo("the report");
    }

    @Test
    void receivesEverySourceAndTheWholeReportWithoutTruncation() {
        List<Source> sources = sources(40);
        String longReport = "Finding. ".repeat(500);

        String message = userMessage(requestFor("passkeys", searchResult(sources, longReport)));

        sources.forEach(source -> assertThat(message).contains(source.url()));
        assertThat(message).contains(longReport.strip());
    }

    @Test
    void rejectsAnEmptySearchWithoutCallingTheModel() {
        AnthropicClient client = Mockito.mock(AnthropicClient.class, Mockito.RETURNS_DEEP_STUBS);
        AnalysisAgent agent = new AnalysisAgent(client, TestFixtures.requests(), TestFixtures.costs(), json);

        assertThatThrownBy(() -> agent.analyze("passkeys", searchResult(List.of(), "")))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("no sources");
        Mockito.verify(client.beta().messages(), Mockito.never()).create(Mockito.any(MessageCreateParams.class));
    }
}
