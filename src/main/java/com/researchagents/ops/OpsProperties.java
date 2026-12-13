package com.researchagents.ops;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Operating the service, bound from the {@code ops.*} section of application.yml.
 *
 * @param globalDailyBudgetUsd estimated spending of all callers together per UTC day. Past it, new requests get
 *                             HTTP 503 until midnight UTC: the last line of defence for the Anthropic bill.
 * @param spendAlertPercent    an alert is sent once a day when spending passes this share of the global budget
 * @param alertWebhookUrl      Slack or Discord incoming webhook that receives alerts; blank to only log them
 * @param alertCooldown        the same alert is sent at most once in this time
 */
@Validated
@ConfigurationProperties(prefix = "ops")
public record OpsProperties(
        @DefaultValue("50.00") @Positive double globalDailyBudgetUsd,
        @DefaultValue("80") @Positive int spendAlertPercent,
        @DefaultValue("") String alertWebhookUrl,
        @DefaultValue("1h") @NotNull Duration alertCooldown) {
}
