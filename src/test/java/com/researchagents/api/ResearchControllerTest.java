package com.researchagents.api;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.researchagents.agent.AgentException;
import com.researchagents.agent.ResearchCoordinator;
import com.researchagents.agent.ResearchPipeline;
import com.researchagents.agent.SearchAgent;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.Usage;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ResearchController.class)
class ResearchControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ResearchCoordinator coordinator;

    @MockitoBean
    private ResearchPipeline pipeline;

    @MockitoBean
    private SearchAgent searchAgent;

    private org.springframework.test.web.servlet.ResultActions postJson(String path, String body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void passesTheTrimmedQuestionToTheCoordinator() throws Exception {
        when(coordinator.research("passkeys")).thenReturn(new CoordinatedResult(
                "the answer", "end_turn", 3, List.of(), Usage.NONE, Usage.NONE, 1000));

        postJson("/api/v1/research", "{\"question\": \"  passkeys  \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("the answer"))
                .andExpect(jsonPath("$.coordinatorTurns").value(3));

        verify(coordinator).research("passkeys");
    }

    @Test
    void rejectsABlankQuestionBeforeAnyAgentRuns() throws Exception {
        for (String path : List.of("/api/v1/research", "/api/v1/research/pipeline", "/api/v1/search")) {
            postJson(path, "{\"question\": \"   \"}").andExpect(status().isBadRequest());
        }
        verifyNoInteractions(coordinator, pipeline, searchAgent);
    }

    @Test
    void rejectsAMissingQuestion() throws Exception {
        postJson("/api/v1/research", "{}").andExpect(status().isBadRequest());
        verifyNoInteractions(coordinator);
    }

    @Test
    void rejectsAQuestionLongerThan2000Characters() throws Exception {
        postJson("/api/v1/research", "{\"question\": \"" + "a".repeat(2001) + "\"}")
                .andExpect(status().isBadRequest());
        verifyNoInteractions(coordinator);
    }

    @Test
    void rejectsMalformedJson() throws Exception {
        postJson("/api/v1/research", "{\"question\": ").andExpect(status().isBadRequest());
    }

    @Test
    void onlyAcceptsPost() throws Exception {
        mvc.perform(get("/api/v1/research")).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void reportsAnAgentFailureAsBadGateway() throws Exception {
        when(searchAgent.search(anyString())).thenThrow(new AgentException("no sources"));

        postJson("/api/v1/search", "{\"question\": \"passkeys\"}")
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.detail").value("no sources"));
    }
}
