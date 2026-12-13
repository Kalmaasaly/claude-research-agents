package com.researchagents;

import static org.assertj.core.api.Assertions.assertThat;

import com.researchagents.api.ResearchController;
import com.researchagents.config.ResearchProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "access.admin-key-sha256=69a5265506c94c77b787a7d7377b7685a0eff82e33920a71e7ee22cd6154953e")
class ResearchAgentsApplicationTest {

    @Autowired
    private ResearchController controller;

    @Autowired
    private ResearchProperties properties;

    @Test
    void startsAndBindsTheConfiguration() {
        assertThat(controller).isNotNull();
        assertThat(properties.model()).isEqualTo("claude-haiku-4-5-20251001");
        assertThat(properties.coordinator().maxSearchDelegations()).isEqualTo(4);
        assertThat(properties.pricing().outputUsdPerMtok()).isEqualTo(5.0);
    }
}
