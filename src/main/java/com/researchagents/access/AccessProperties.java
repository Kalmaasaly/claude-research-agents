package com.researchagents.access;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Who may call the API, bound from the {@code access.*} section of application.yml. The callers themselves are
 * managed with the admin API ({@code /admin/v1/clients}) and kept in the database.
 *
 * @param enabled                  requires an API key on every {@code /api/} request and applies the per-caller
 *                                 limits. Set to {@code false} only for local development: anyone who can reach
 *                                 the service can then use it without a key.
 * @param adminKeySha256           SHA-256 of the admin key that manages callers; blank turns the admin API off.
 *                                 Required when access is enabled, or no caller could ever be created.
 * @param defaultRequestsPerMinute limit of a new caller when the admin does not give one
 * @param defaultMaxConcurrent     limit of a new caller when the admin does not give one
 * @param defaultDailyBudgetUsd    limit of a new caller when the admin does not give one
 */
@Validated
@ConfigurationProperties(prefix = "access")
public record AccessProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("") @Pattern(regexp = "|(?i)[0-9a-f]{64}", message = "must be a SHA-256 hash: 64 hex characters")
        String adminKeySha256,
        @DefaultValue("10") @Positive int defaultRequestsPerMinute,
        @DefaultValue("2") @Positive int defaultMaxConcurrent,
        @DefaultValue("5.00") @Positive double defaultDailyBudgetUsd) {

    public boolean adminEnabled() {
        return adminKeySha256 != null && !adminKeySha256.isBlank();
    }
}
