package com.researchagents.agent;

import static com.researchagents.agent.TestFixtures.systemPrompt;
import static com.researchagents.agent.TestFixtures.userMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.agent.TestFixtures.RequestCaptured;
import com.researchagents.api.dto.ReportResult;
import com.researchagents.api.dto.ResearchReport;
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
    void requestsStructuredOutputWithEveryReportField() {
        MessageCreateParams request = requestFor("question", "Title", "synthesis");

        JsonNode schema = json.valueToTree(
                request.outputConfig().orElseThrow().format().orElseThrow().schema()._additionalProperties());
        assertThat(schema.get("type").asText()).isEqualTo("object");
        assertThat(schema.get("additionalProperties").asBoolean()).isFalse();
        assertThat(schema.get("required")).extracting(JsonNode::asText)
                .containsExactly("title", "executive_summary", "findings", "conflicting_evidence",
                        "confidence_and_limitations", "open_gaps", "references");
        assertThat(schema.at("/properties/findings/items/required")).extracting(JsonNode::asText)
                .containsExactly("theme", "claim", "citations");
        assertThat(schema.at("/properties/references/items/required")).extracting(JsonNode::asText)
                .containsExactly("number", "title", "url", "published");
    }

    @Test
    void isToldToCiteOnlySourcesFromTheSynthesisAndNeverInventUrls() {
        assertThat(systemPrompt(requestFor("question", "Title", "synthesis")))
                .contains("Cite only sources present in the synthesis you received",
                        "Never add a source from your own knowledge",
                        "Every claim in findings carries at least one citation number",
                        "Every citation number matches the number of an entry in references",
                        "Every reference number is used at least once",
                        "Each source appears in references only once",
                        "Do not invent, infer, or complete URLs");
    }

    @Test
    void parsesTheJsonReportAndRendersItAsMarkdown() {
        String reportJson = """
                {"title": "Juniors at work",
                 "executive_summary": "Hybrid works best.",
                 "findings": [{"theme": "Mentorship", "claim": "Office time helps feedback.", "citations": [1]}],
                 "conflicting_evidence": [],
                 "confidence_and_limitations": "Medium confidence.",
                 "references": [{"number": 1, "title": "Study A", "url": "https://example.org/a", "published": ""}]}""";
        ReportAgent agent = new ReportAgent(TestFixtures.replyingClient(reportJson), TestFixtures.requests(),
                TestFixtures.costs(), json);

        ReportResult result = agent.write("question", "Title", "synthesis");

        assertThat(result.structured().findings()).singleElement()
                .satisfies(f -> assertThat(f.citations()).containsExactly(1));
        assertThat(result.report())
                .startsWith("# Juniors at work")
                .contains("## Executive Summary", "### Mentorship", "Office time helps feedback. [1]",
                        "## Conflicting Evidence", "## Confidence and Limitations",
                        "## References", "[1] Study A. https://example.org/a");
    }

    @Test
    void aRevisionReceivesTheProblemsThePreviousReportAndTheSynthesis() throws Exception {
        AtomicReference<MessageCreateParams> captured = new AtomicReference<>();
        ReportAgent agent = new ReportAgent(TestFixtures.capturingClient(captured), TestFixtures.requests(),
                TestFixtures.costs(), json);
        ResearchReport previous = new ResearchReport("T", "S",
                List.of(new ResearchReport.Finding("Theme", "Claim.", List.of(7))), List.of(), "L", List.of());

        assertThatThrownBy(() -> agent.revise("question", "the synthesis", previous,
                List.of("Finding 1 (\"Claim.\") cites [7], which is not in the references.")))
                .isInstanceOf(RequestCaptured.class);

        String message = userMessage(captured.get());
        assertThat(message).startsWith(ReportAgent.REVISE_PREFIX);
        JsonNode input = json.readTree(message.substring(ReportAgent.REVISE_PREFIX.length()));
        assertThat(input.get("problems").get(0).asText()).contains("cites [7]");
        assertThat(input.at("/previousReport/findings/0/citations/0").asInt()).isEqualTo(7);
        assertThat(input.get("synthesis").asText()).isEqualTo("the synthesis");
        assertThat(captured.get().outputConfig()).isPresent();
    }

    @Test
    void rejectsAReplyThatIsNotAReport() {
        ReportAgent agent = new ReportAgent(TestFixtures.replyingClient("# Just Markdown"), TestFixtures.requests(),
                TestFixtures.costs(), json);

        assertThatThrownBy(() -> agent.write("question", "Title", "synthesis"))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("did not return a report matching the schema");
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
