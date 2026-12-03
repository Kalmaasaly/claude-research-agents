package com.researchagents.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class ResearchPropertiesTest {

    private static ResearchProperties.Search bindSearch(Map<String, String> settings) {
        Binder binder = new Binder(new MapConfigurationPropertySource(settings));
        return binder.bind("research.search", ResearchProperties.Search.class).get();
    }

    @Test
    void webSearchIsEnabledWhenTheSettingIsMissing() {
        ResearchProperties.Search search = bindSearch(Map.of(
                "research.search.max-web-searches", "10",
                "research.search.max-continuations", "5"));

        assertThat(search.webSearchEnabled()).isTrue();
    }

    @Test
    void webSearchCanBeDisabledExplicitly() {
        ResearchProperties.Search search = bindSearch(Map.of(
                "research.search.max-web-searches", "10",
                "research.search.max-continuations", "5",
                "research.search.web-search-enabled", "false"));

        assertThat(search.webSearchEnabled()).isFalse();
    }
}
