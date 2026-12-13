package com.researchagents.api;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.researchagents.access.AccessProperties;
import com.researchagents.access.ApiKeys;
import com.researchagents.access.UsageLimiter;
import com.researchagents.agent.IterativeResearch;
import com.researchagents.agent.ResearchCoordinator;
import com.researchagents.agent.ResearchPipeline;
import com.researchagents.agent.SearchAgent;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Usage;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;
import com.researchagents.config.ResearchProperties;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** API keys and per-client limits on the web layer. */
@WebMvcTest(ResearchController.class)
@Import({ApiKeys.class, UsageLimiter.class, ResearchTasks.class})
@EnableConfigurationProperties({AccessProperties.class, ResearchProperties.class})
@TestPropertySource(properties = {
        "access.clients[0].id=acme",
        "access.clients[0].key-sha256=" + ResearchControllerTest.TEST_KEY_SHA256,
        "access.clients[0].requests-per-minute=3",
        "access.clients[0].daily-budget-usd=2.00",
        // other-key
        "access.clients[1].id=other",
        "access.clients[1].key-sha256=580843d03d2216ff1a275d0991bad66e4d1af871171d929e9de604b7959f9bca"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ApiAccessTest {

    private static final String QUESTION = "{\"question\": \"passkeys\"}";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ResearchCoordinator coordinator;

    @MockitoBean
    private IterativeResearch iterativeResearch;

    @MockitoBean
    private ResearchPipeline pipeline;

    @MockitoBean
    private SearchAgent searchAgent;

    private ResultActions research(String headerName, String headerValue) throws Exception {
        var request = post("/api/v1/research").contentType(MediaType.APPLICATION_JSON).content(QUESTION);
        if (headerName != null) {
            request.header(headerName, headerValue);
        }
        return mvc.perform(request);
    }

    private void researchCosts(double usd) {
        when(coordinator.research(anyString())).thenReturn(new CoordinatedResult("# Report", "report_completed",
                null, 4, List.of(), Usage.NONE, new Usage(0, 0, 0, usd), 1000));
    }

    @Test
    void rejectsARequestWithoutAKeyBeforeAnyAgentRuns() throws Exception {
        research(null, null)
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE)))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("API key is required")));
        verifyNoInteractions(coordinator);
    }

    @Test
    void rejectsAnUnknownKey() throws Exception {
        research("X-API-Key", "stolen-guess")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("The API key is not valid."));
        research("Authorization", "Bearer stolen-guess").andExpect(status().isUnauthorized());
        research("Authorization", "Basic dGVzdC1rZXk6").andExpect(status().isUnauthorized());
        verifyNoInteractions(coordinator);
    }

    @Test
    void acceptsTheKeyAsABearerTokenOrInXApiKey() throws Exception {
        researchCosts(0.10);
        research("Authorization", "Bearer test-key").andExpect(status().isOk());
        research("authorization", "bearer test-key").andExpect(status().isOk());
        research("X-API-Key", "test-key").andExpect(status().isOk());
    }

    @Test
    void appliesThePerMinuteLimitPerClient() throws Exception {
        researchCosts(0.01);
        for (int i = 0; i < 3; i++) {
            research("X-API-Key", "test-key").andExpect(status().isOk());
        }
        research("X-API-Key", "test-key")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.detail").value("Rate limit reached: 3 requests per minute."));

        research("X-API-Key", "other-key").andExpect(status().isOk());
    }

    @Test
    void chargesTheRealCostToTheDailyBudgetAndStopsWhenItIsSpent() throws Exception {
        researchCosts(0.75);
        research("X-API-Key", "test-key").andExpect(status().isOk());
        research("X-API-Key", "test-key").andExpect(status().isOk());

        mvc.perform(get("/api/v1/usage").header("X-API-Key", "test-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clientId").value("acme"))
                .andExpect(jsonPath("$.spentUsd").value(1.50))
                .andExpect(jsonPath("$.dailyBudgetUsd").value(2.00))
                .andExpect(jsonPath("$.requestsLastMinute").value(2))
                .andExpect(jsonPath("$.running").value(0));

        // 1.50 spent + a run that can cost up to research.coordinator.max-budget-usd (1.00) > 2.00
        research("X-API-Key", "test-key")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith("Daily budget reached")));
    }

    @Test
    void refusesARefinedRunThatCanCostMoreThanTheDailyBudget() throws Exception {
        mvc.perform(post("/api/v1/research/refine").header("X-API-Key", "test-key")
                        .contentType(MediaType.APPLICATION_JSON).content(QUESTION))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().doesNotExist("Retry-After"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString(
                        "can cost up to $3.50, more than the daily budget of $2.00")));
        verifyNoInteractions(iterativeResearch);
    }

    @Test
    void chargesTheSearchEndpointToo() throws Exception {
        when(searchAgent.search(anyString())).thenReturn(new SearchResult("summary", List.of("passkeys"), List.of(), "end_turn", 1,
                new Usage(0, 0, 3, 0.05)));
        mvc.perform(post("/api/v1/search").header("X-API-Key", "test-key")
                        .contentType(MediaType.APPLICATION_JSON).content(QUESTION))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/usage").header("X-API-Key", "test-key"))
                .andExpect(jsonPath("$.spentUsd").value(0.05));
    }
}
