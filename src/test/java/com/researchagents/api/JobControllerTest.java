package com.researchagents.api;

import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.researchagents.agent.AgentException;
import com.researchagents.agent.IterativeResearch;
import com.researchagents.agent.ResearchCoordinator;
import com.researchagents.agent.ResearchPipeline;
import com.researchagents.agent.SearchAgent;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.RefinedResult;
import com.researchagents.api.dto.Usage;
import java.util.List;
import java.util.concurrent.TimeUnit;
import com.researchagents.store.ClientStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@WebMvcTest(JobController.class)
@Import(WebTestConfig.class)
@TestPropertySource(properties = WebTestConfig.ADMIN_KEY_PROPERTY)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class JobControllerTest {

    private static final String QUESTION = "{\"question\": \" passkeys \"}";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ClientStore clients;

    @BeforeEach
    void seedCallers() {
        WebTestConfig.seed(clients, "acme", WebTestConfig.TEST_KEY_SHA256, 10, 2, 10.00);
        WebTestConfig.seed(clients, "other", WebTestConfig.OTHER_KEY_SHA256, 10, 2, 5.00);
    }

    @MockitoBean
    private ResearchCoordinator coordinator;

    @MockitoBean
    private IterativeResearch iterativeResearch;

    @MockitoBean
    private ResearchPipeline pipeline;

    @MockitoBean
    private SearchAgent searchAgent;

    private ResultActions submit(String path, String key) throws Exception {
        return mvc.perform(post("/api/v1/jobs/" + path).header("X-API-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(QUESTION));
    }

    private String submitted(String path) throws Exception {
        String body = submit(path, "test-key").andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    /** Polls the job until it has finished, as a client would. */
    private ResultActions awaitFinished(String id) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            ResultActions poll = mvc.perform(get("/api/v1/jobs/" + id).header("X-API-Key", "test-key"));
            String status = JsonPath.read(poll.andReturn().getResponse().getContentAsString(), "$.status");
            if (status.equals("SUCCEEDED") || status.equals("FAILED") || System.nanoTime() > deadline) {
                return poll;
            }
            Thread.sleep(10);
        }
    }

    @Test
    void acceptsTheJobAtOnceAndReturnsTheResultWhenItIsDone() throws Exception {
        when(coordinator.research("passkeys")).thenReturn(new CoordinatedResult("# Report", "report_completed",
                null, 4, List.of(), Usage.NONE, new Usage(0, 0, 0, 0.42), 1000));

        String body = submit("research", "test-key")
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", matchesPattern("/api/v1/jobs/[0-9a-f-]{36}")))
                .andExpect(jsonPath("$.type").value("research"))
                .andExpect(jsonPath("$.question").value("passkeys"))
                .andExpect(jsonPath("$.result").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.id");

        awaitFinished(id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.estimatedCostUsd").value(0.42))
                .andExpect(jsonPath("$.result.answer").value("# Report"))
                .andExpect(jsonPath("$.result.stopReason").value("report_completed"))
                .andExpect(jsonPath("$.error").doesNotExist());

        mvc.perform(get("/api/v1/jobs").header("X-API-Key", "test-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id))
                .andExpect(jsonPath("$[0].result").doesNotExist());
    }

    @Test
    void refineJobsPassTheFactCheckFlag() throws Exception {
        when(iterativeResearch.research("passkeys", false)).thenReturn(new RefinedResult("# Refined",
                "meets_criteria", 1, List.of(9), List.of(), new Usage(0, 0, 0, 0.30), 1000, null));

        String body = mvc.perform(post("/api/v1/jobs/research/refine").header("X-API-Key", "test-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\": \"passkeys\", \"factCheck\": false}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.type").value("refine"))
                .andExpect(jsonPath("$.factCheck").value(false))
                .andReturn().getResponse().getContentAsString();

        awaitFinished(JsonPath.read(body, "$.id"))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.result.answer").value("# Refined"));
    }

    @Test
    void aFailedJobReturnsTheProblem() throws Exception {
        when(searchAgent.search(anyString())).thenThrow(new AgentException("no sources"));

        awaitFinished(submitted("search"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.error.status").value(502))
                .andExpect(jsonPath("$.error.detail").value(ApiExceptionHandler.RESEARCH_FAILED))
                .andExpect(jsonPath("$.error.errorId").exists())
                .andExpect(jsonPath("$.result").doesNotExist());
    }

    @Test
    void anotherCallersJobIsNotFound() throws Exception {
        when(coordinator.research(anyString())).thenReturn(new CoordinatedResult("# Report", "report_completed",
                null, 4, List.of(), Usage.NONE, Usage.NONE, 1000));
        String id = submitted("research");

        mvc.perform(get("/api/v1/jobs/" + id).header("X-API-Key", "other-key"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/jobs").header("X-API-Key", "other-key"))
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void validatesTheRequestAndTheKeyBeforeQueueing() throws Exception {
        mvc.perform(post("/api/v1/jobs/research").header("X-API-Key", "test-key")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\": \"  \"}"))
                .andExpect(status().isBadRequest());
        submit("research", "wrong-key").andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/jobs")).andExpect(status().isUnauthorized());

        verifyNoInteractions(coordinator);
        mvc.perform(get("/api/v1/jobs").header("X-API-Key", "test-key")).andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void appliesTheCallersLimitsWhenTheJobIsSubmitted() throws Exception {
        // max-concurrent is 2 (the default): queued and running jobs both count
        when(iterativeResearch.research(anyString())).thenAnswer(invocation -> {
            Thread.sleep(2000);
            return null;
        });
        submit("research/refine", "test-key").andExpect(status().isAccepted());
        submit("research/refine", "test-key").andExpect(status().isAccepted());

        submit("research/refine", "test-key")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("limit is 2")));
    }
}
