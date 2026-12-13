package com.researchagents.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class DatabaseUrlEnvironmentPostProcessorTest {

    private final DatabaseUrlEnvironmentPostProcessor processor = new DatabaseUrlEnvironmentPostProcessor();

    @Test
    void readsRendersInternalUrlWithoutAPort() {
        Map<String, Object> properties = DatabaseUrlEnvironmentPostProcessor.toDataSource(
                "postgresql://researchdesk:s3cr%40t@dpg-abc123-a/researchdesk");

        assertThat(properties)
                .containsEntry("spring.datasource.url", "jdbc:postgresql://dpg-abc123-a/researchdesk")
                .containsEntry("spring.datasource.username", "researchdesk")
                .containsEntry("spring.datasource.password", "s3cr@t");
    }

    @Test
    void keepsThePortAndQuery() {
        Map<String, Object> properties = DatabaseUrlEnvironmentPostProcessor.toDataSource(
                "postgres://u:p+q@db.example.com:6543/app?sslmode=require");

        assertThat(properties)
                .containsEntry("spring.datasource.url", "jdbc:postgresql://db.example.com:6543/app?sslmode=require")
                .containsEntry("spring.datasource.password", "p+q");
    }

    @Test
    void overridesTheSeparateVariablesWhenSet() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/researchdesk")
                .withProperty("DATABASE_URL", "postgresql://u:p@render-host/researchdesk");

        processor.postProcessEnvironment(environment, null);

        assertThat(environment.getProperty("spring.datasource.url"))
                .isEqualTo("jdbc:postgresql://render-host/researchdesk");
        assertThat(environment.getProperty("spring.datasource.username")).isEqualTo("u");
    }

    @Test
    void changesNothingWhenUnset() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/researchdesk");

        processor.postProcessEnvironment(environment, null);

        assertThat(environment.getProperty("spring.datasource.url"))
                .isEqualTo("jdbc:postgresql://localhost:5432/researchdesk");
    }

    @Test
    void refusesAnUrlThatIsNotPostgres() {
        assertThatThrownBy(() -> DatabaseUrlEnvironmentPostProcessor.toDataSource("mysql://u:p@h/db"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("postgresql://");
    }
}
