package com.researchagents.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Background jobs ({@code /api/v1/jobs}), bound from the {@code jobs.*} section of application.yml.
 *
 * @param workers       jobs that run at the same time, across all clients
 * @param queueCapacity jobs that can wait for a worker; a job submitted when the queue is full gets HTTP 503
 * @param retention     how long a finished job and its result can be read
 */
@Validated
@ConfigurationProperties(prefix = "jobs")
public record JobsProperties(
        @DefaultValue("4") @Positive int workers,
        @DefaultValue("100") @Positive int queueCapacity,
        @DefaultValue("24h") @NotNull Duration retention) {
}
