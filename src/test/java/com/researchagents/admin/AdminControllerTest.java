package com.researchagents.admin;

import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.researchagents.agent.IterativeResearch;
import com.researchagents.agent.ResearchCoordinator;
import com.researchagents.agent.ResearchPipeline;
import com.researchagents.agent.SearchAgent;
import com.researchagents.api.ResearchController;
import com.researchagents.api.WebTestConfig;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.Usage;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest({AdminController.class, ResearchController.class})
@Import(WebTestConfig.class)
@TestPropertySource(properties = {WebTestConfig.ADMIN_KEY_PROPERTY, "access.default-daily-budget-usd=7.50"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AdminControllerTest {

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

    private ResultActions admin(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Admin-Key", WebTestConfig.ADMIN_KEY));
    }

    private String createClient(String body) throws Exception {
        String response = admin(post("/admin/v1/clients").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.apiKey");
    }

    private ResultActions research(String key) throws Exception {
        return mvc.perform(post("/api/v1/research").header("X-API-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"question\": \"passkeys\"}"));
    }

    @Test
    void refusesRequestsWithoutTheAdminKey() throws Exception {
        mvc.perform(get("/admin/v1/clients")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/v1/clients").header("X-Admin-Key", "wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/v1/clients").header("Authorization", "Bearer " + WebTestConfig.TEST_KEY))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/v1/clients").header("Authorization", "Bearer " + WebTestConfig.ADMIN_KEY))
                .andExpect(status().isOk());
    }

    @Test
    void createsACallerWhoseKeyWorksAtOnceWithoutARestart() throws Exception {
        when(coordinator.research(anyString())).thenReturn(new CoordinatedResult("# Report", "report_completed",
                null, 4, List.of(), Usage.NONE, new Usage(0, 0, 0, 0.30), 1000));

        String response = admin(post("/admin/v1/clients").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\": \"acme\", \"requestsPerMinute\": 5}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/admin/v1/clients/acme"))
                .andExpect(jsonPath("$.apiKey").value(matchesPattern("rd_[0-9a-f]{48}")))
                .andExpect(jsonPath("$.client.id").value("acme"))
                .andExpect(jsonPath("$.client.requestsPerMinute").value(5))
                .andExpect(jsonPath("$.client.maxConcurrent").value(2))
                .andExpect(jsonPath("$.client.dailyBudgetUsd").value(7.50))
                .andExpect(jsonPath("$.client.active").value(true))
                .andExpect(jsonPath("$.client.keySha256").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String key = JsonPath.read(response, "$.apiKey");

        research(key).andExpect(status().isOk());
        mvc.perform(get("/api/v1/usage").header("X-API-Key", key))
                .andExpect(jsonPath("$.clientId").value("acme"))
                .andExpect(jsonPath("$.spentUsd").value(0.30));
    }

    @Test
    void validatesNewCallersAndRefusesADuplicateId() throws Exception {
        admin(post("/admin/v1/clients").contentType(MediaType.APPLICATION_JSON).content("{\"id\": \"Bad Id\"}"))
                .andExpect(status().isBadRequest());
        admin(post("/admin/v1/clients").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\": \"acme\", \"dailyBudgetUsd\": -1}"))
                .andExpect(status().isBadRequest());
        createClient("{\"id\": \"acme\"}");
        admin(post("/admin/v1/clients").contentType(MediaType.APPLICATION_JSON).content("{\"id\": \"acme\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void changesLimitsReplacesTheKeyAndRevokes() throws Exception {
        String oldKey = createClient("{\"id\": \"acme\"}");

        admin(patch("/admin/v1/clients/acme").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyBudgetUsd\": 20}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyBudgetUsd").value(20.0))
                .andExpect(jsonPath("$.requestsPerMinute").value(10));

        String rotated = admin(post("/admin/v1/clients/acme/key"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String newKey = JsonPath.read(rotated, "$.apiKey");
        mvc.perform(get("/api/v1/usage").header("X-API-Key", oldKey)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/usage").header("X-API-Key", newKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyBudgetUsd").value(20.0));

        admin(delete("/admin/v1/clients/acme")).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/usage").header("X-API-Key", newKey)).andExpect(status().isUnauthorized());
        admin(get("/admin/v1/clients/acme")).andExpect(jsonPath("$.active").value(false));
        admin(get("/admin/v1/clients")).andExpect(jsonPath("$[0].id").value("acme"));

        admin(patch("/admin/v1/clients/nobody").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void reportsUsagePerCallerPerDayAsJsonOrCsv() throws Exception {
        when(coordinator.research(anyString())).thenReturn(new CoordinatedResult("# Report", "report_completed",
                null, 4, List.of(), Usage.NONE, new Usage(0, 0, 0, 0.25), 1000));
        String key = createClient("{\"id\": \"acme\"}");
        research(key).andExpect(status().isOk());
        research(key).andExpect(status().isOk());
        String today = LocalDate.now(ZoneOffset.UTC).toString();

        admin(get("/admin/v1/usage"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].day").value(today))
                .andExpect(jsonPath("$[0].clientId").value("acme"))
                .andExpect(jsonPath("$[0].requests").value(2))
                .andExpect(jsonPath("$[0].costUsd").value(0.50));

        admin(get("/admin/v1/usage").param("from", today).param("to", today).param("format", "csv"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", startsWith("text/csv")))
                .andExpect(content().string("day,client_id,requests,cost_usd\n" + today + ",acme,2,0.5000\n"));

        admin(get("/admin/v1/usage").param("from", "2026-02-01").param("to", "2026-01-01"))
                .andExpect(status().isBadRequest());
    }
}
