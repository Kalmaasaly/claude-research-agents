package com.researchagents.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaMessageParam;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTextBlock;
import com.anthropic.models.beta.messages.BetaToolUseBlock;
import com.anthropic.models.beta.messages.BetaUsage;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.researchagents.api.dto.AnalysisResult;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.Delegation;
import com.researchagents.api.dto.Delegation.Status;
import com.researchagents.api.dto.ReportResult;
import com.researchagents.api.dto.SynthesisResult;
import com.researchagents.api.dto.Usage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * Runs the whole coordinator loop against a scripted Claude: no network, no cost.
 * Each scripted turn is what the coordinator model "answers" on that call.
 */
class ResearchCoordinatorFlowTest {

    private static final String REPORT = """
            # Juniors at work

            ## Executive Summary
            Office time helps feedback [1].

            ## References
            1. Study A, https://example.org/a""";

    private final AnthropicClient client = mock(AnthropicClient.class, Mockito.RETURNS_DEEP_STUBS);
    private final SearchAgent searchAgent = mock(SearchAgent.class);
    private final AnalysisAgent analysisAgent = mock(AnalysisAgent.class);
    private final SynthesisAgent synthesisAgent = mock(SynthesisAgent.class);
    private final ReportAgent reportAgent = mock(ReportAgent.class);
    private ResearchCoordinator coordinator;

    @BeforeEach
    void setUp() {
        coordinator = new ResearchCoordinator(client, TestFixtures.requests(), TestFixtures.costs(),
                TestFixtures.properties(), searchAgent, analysisAgent, synthesisAgent, reportAgent,
                new ObjectMapper());
        when(searchAgent.search(anyString()))
                .thenReturn(TestFixtures.searchResult(TestFixtures.sources(2), "search report"));
        when(analysisAgent.analyze(anyString(), any()))
                .thenReturn(new AnalysisResult("claim [Study 1, https://example.org/passkeys/report-1]",
                        "end_turn", Usage.NONE));
        when(synthesisAgent.synthesize(anyString(), anyList()))
                .thenReturn(new SynthesisResult("synthesis with https://example.org/a", "end_turn", Usage.NONE));
        when(reportAgent.write(anyString(), anyString(), anyString()))
                .thenReturn(new ReportResult(REPORT, "end_turn", Usage.NONE));
    }

    @Test
    void returnsTheReportExactlyAndEndsTheRunWithoutAnotherCoordinatorTurn() {
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                turn(call("t2", "analysis_agent", Map.of("focus", "mentorship", "search_ids", List.of(1)))),
                turn(call("t3", "synthesis_agent", Map.of("analysis_ids", List.of(1)))),
                turn(call("t4", "report_agent", Map.of("title", "Juniors at work"))),
                finalText("A rewritten answer that must never be returned"));

        CoordinatedResult result = coordinator.research("Office or remote for juniors?");

        assertThat(result.answer()).isEqualTo(REPORT);
        assertThat(result.stopReason()).isEqualTo(ResearchCoordinator.REPORT_COMPLETED);
        assertThat(result.coordinatorTurns()).isEqualTo(4);
        assertThat(result.delegations()).extracting(Delegation::agent)
                .containsExactly("search_agent", "analysis_agent", "synthesis_agent", "report_agent");
        assertThat(result.delegations()).allMatch(d -> d.status() == Status.COMPLETED);
        verify(client.beta().messages(), times(4)).create(any(MessageCreateParams.class));
        verify(reportAgent).write("Office or remote for juniors?", "Juniors at work",
                "synthesis with https://example.org/a");
    }

    @Test
    void refusesToWriteTheReportBeforeThereIsASynthesis() {
        script(
                turn(call("t1", "report_agent", Map.of("title", "Too early"))),
                finalText("No report could be written."));

        CoordinatedResult result = coordinator.research("question");

        assertThat(result.delegations()).singleElement()
                .satisfies(d -> {
                    assertThat(d.agent()).isEqualTo("report_agent");
                    assertThat(d.status()).isEqualTo(Status.FAILED);
                });
        assertThat(result.stopReason()).isEqualTo("end_turn");
        verify(reportAgent, never()).write(anyString(), anyString(), anyString());
    }

    @Test
    void keepsTheFullSynthesisForTheReportAndOnlyConfirmsItToTheCoordinator() {
        script(
                turn(call("t1", "search_agent", Map.of("topic", "mentorship"))),
                turn(call("t2", "analysis_agent", Map.of("focus", "mentorship", "search_ids", List.of(1)))),
                turn(call("t3", "synthesis_agent", Map.of("analysis_ids", List.of(1)))),
                finalText("stopped before the report"));

        coordinator.research("question");

        ArgumentCaptor<MessageCreateParams> sent = ArgumentCaptor.forClass(MessageCreateParams.class);
        verify(client.beta().messages(), times(4)).create(sent.capture());
        String lastRequest = sent.getAllValues().get(3).toString();
        assertThat(lastRequest).contains("Synthesis complete").doesNotContain("synthesis with https://example.org/a");
        verify(synthesisAgent).synthesize(eq("question"), anyList());
    }

    // ---------------------------------------------------------------------------------------------
    // Scripted coordinator turns
    // ---------------------------------------------------------------------------------------------

    private void script(BetaMessage first, BetaMessage... rest) {
        when(client.beta().messages().create(any(MessageCreateParams.class))).thenReturn(first, rest);
    }

    private static BetaMessage turn(BetaContentBlock... toolCalls) {
        return message(List.of(toolCalls), BetaStopReason.TOOL_USE);
    }

    private static BetaMessage finalText(String text) {
        BetaTextBlock textBlock = mock(BetaTextBlock.class);
        when(textBlock.text()).thenReturn(text);
        BetaContentBlock block = mock(BetaContentBlock.class);
        when(block.toolUse()).thenReturn(Optional.empty());
        when(block.text()).thenReturn(Optional.of(textBlock));
        return message(List.of(block), BetaStopReason.END_TURN);
    }

    private static BetaContentBlock call(String id, String tool, Map<String, Object> input) {
        BetaToolUseBlock use = mock(BetaToolUseBlock.class);
        when(use.id()).thenReturn(id);
        when(use.name()).thenReturn(tool);
        when(use._input()).thenReturn(JsonValue.from(input));
        BetaContentBlock block = mock(BetaContentBlock.class);
        when(block.text()).thenReturn(Optional.empty());
        when(block.toolUse()).thenReturn(Optional.of(use));
        return block;
    }

    private static BetaMessage message(List<BetaContentBlock> content, BetaStopReason stopReason) {
        BetaUsage usage = mock(BetaUsage.class);
        when(usage.inputTokens()).thenReturn(100L);
        when(usage.outputTokens()).thenReturn(10L);
        when(usage.serverToolUse()).thenReturn(Optional.empty());

        BetaMessage message = mock(BetaMessage.class);
        when(message.content()).thenReturn(content);
        when(message.stopReason()).thenReturn(Optional.of(stopReason));
        when(message.usage()).thenReturn(usage);
        when(message.toParam()).thenReturn(BetaMessageParam.ofAssistant("(tool calls)"));
        return message;
    }
}
