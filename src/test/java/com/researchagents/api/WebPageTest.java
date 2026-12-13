package com.researchagents.api;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.researchagents.agent.IterativeResearch;
import com.researchagents.agent.ResearchCoordinator;
import com.researchagents.agent.ResearchPipeline;
import com.researchagents.agent.SearchAgent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** The web page is public, needs no API key, and is served with the security headers. */
@WebMvcTest(ResearchController.class)
@Import(WebTestConfig.class)
@TestPropertySource(properties = WebTestConfig.ADMIN_KEY_PROPERTY)
class WebPageTest {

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

    @Test
    void servesThePageWithoutAKeyAndWithSecurityHeaders() throws Exception {
        mvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<title>ResearchDesk</title>")))
                .andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")))
                .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    @Test
    void servesTheScriptStylesAndLegalPages() throws Exception {
        for (String path : new String[] {"/app.js", "/app.css", "/terms.html", "/privacy.html", "/admin.js"}) {
            mvc.perform(get(path)).andExpect(status().isOk());
        }
    }

    @Test
    void servesTheAdminPageWithoutTheAdminKeyButKeepsItOutOfSearchEngines() throws Exception {
        mvc.perform(get("/admin.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("noindex")))
                .andExpect(header().string("X-Frame-Options", "DENY"));
        mvc.perform(get("/admin/v1/clients")).andExpect(status().isUnauthorized());
    }

    @Test
    void theApiStillNeedsAKey() throws Exception {
        mvc.perform(get("/api/v1/usage"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")));
    }
}
