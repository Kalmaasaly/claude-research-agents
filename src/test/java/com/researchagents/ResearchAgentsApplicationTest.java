package com.researchagents;

import static org.assertj.core.api.Assertions.assertThat;

import com.researchagents.api.ResearchController;
import com.researchagents.config.ResearchProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "access.clients[0].id=test",
        "access.clients[0].key-sha256=62af8704764faf8ea82fc61ce9c4c3908b6cb97d463a634e9e587d7c885db0ef"})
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
