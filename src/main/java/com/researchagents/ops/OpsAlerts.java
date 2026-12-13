package com.researchagents.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Tells the operator about problems that need a person: Claude rejecting the Anthropic key, a low credit
 * balance, spending close to the global daily budget. Every alert is logged at ERROR; when
 * {@code ops.alert-webhook-url} is set it is also posted to that Slack or Discord webhook. Alerts carry no
 * caller data, only what happened and an error id.
 */
@Component
public class OpsAlerts {

    private static final Logger log = LoggerFactory.getLogger(OpsAlerts.class);

    private final OpsProperties properties;
    private final Clock clock;
    private final HttpClient http;
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Instant> lastSent = new ConcurrentHashMap<>();

    @Autowired
    public OpsAlerts(OpsProperties properties) {
        this(properties, Clock.systemUTC(),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    OpsAlerts(OpsProperties properties, Clock clock, HttpClient http) {
        this.properties = properties;
        this.clock = clock;
        this.http = http;
    }

    /**
     * Sends an alert, unless one with the same {@code key} was sent within {@code ops.alert-cooldown}.
     *
     * @return whether it was sent
     */
    public boolean alert(String key, String message) {
        Instant now = clock.instant();
        Instant previous = lastSent.get(key);
        if (previous != null && previous.plus(properties.alertCooldown()).isAfter(now)) {
            return false;
        }
        lastSent.put(key, now);
        log.error("ALERT [{}] {}", key, message);
        String url = properties.alertWebhookUrl();
        if (url != null && !url.isBlank()) {
            post(url, "[ResearchDesk] " + message);
        }
        return true;
    }

    private void post(String url, String text) {
        try {
            // "text" is read by Slack, "content" by Discord
            String body = json.writeValueAsString(Map.of("text", text, "content", text));
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((response, error) -> {
                if (error != null) {
                    log.warn("Could not send the alert to the webhook: {}", error.getMessage());
                } else if (response.statusCode() >= 300) {
                    log.warn("The alert webhook answered HTTP {}", response.statusCode());
                }
            });
        } catch (Exception e) {
            log.warn("Could not send the alert to the webhook: {}", e.getMessage());
        }
    }
}
