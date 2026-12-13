package com.researchagents.access;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Who may call the API and how much, bound from the {@code access.*} section of application.yml.
 *
 * @param enabled requires an API key on every {@code /api/} request and applies the per-client limits.
 *                Set to {@code false} only for local development: anyone who can reach the service can
 *                then spend the Anthropic credits without limit.
 * @param clients the callers and their limits; the service does not start when access is enabled and
 *                this list is empty
 */
@Validated
@ConfigurationProperties(prefix = "access")
public record AccessProperties(
        @DefaultValue("true") boolean enabled,
        @NotNull @Valid @DefaultValue List<Client> clients) {

    /**
     * One caller. The key itself is never stored, only its SHA-256 hash.
     *
     * @param id                a name for the caller, used in logs and in {@code GET /api/v1/usage}
     * @param keySha256         SHA-256 of the caller's API key, 64 hex characters
     * @param requestsPerMinute requests accepted in any 60 seconds
     * @param maxConcurrent     requests running at the same time
     * @param dailyBudgetUsd    estimated spending allowed per UTC day. Before a request starts, the most it can
     *                          cost is reserved against this budget; when it ends, its real cost is charged.
     */
    public record Client(
            @NotBlank String id,
            @NotBlank @Pattern(regexp = "(?i)[0-9a-f]{64}", message = "must be a SHA-256 hash: 64 hex characters")
            String keySha256,
            @DefaultValue("10") @Positive int requestsPerMinute,
            @DefaultValue("2") @Positive int maxConcurrent,
            @DefaultValue("5.00") @Positive double dailyBudgetUsd) {
    }
}
