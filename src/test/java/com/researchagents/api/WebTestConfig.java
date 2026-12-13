package com.researchagents.api;

import com.researchagents.access.AccessProperties;
import com.researchagents.access.ApiClient;
import com.researchagents.access.UsageLimiter;
import com.researchagents.config.ResearchProperties;
import com.researchagents.ops.OpsAlerts;
import com.researchagents.ops.OpsProperties;
import com.researchagents.store.ClientStore;
import com.researchagents.store.MemoryClientStore;
import com.researchagents.store.MemoryJobStore;
import com.researchagents.store.MemoryUsageLedger;
import java.time.Instant;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;

/**
 * What a web-layer test needs besides the controller: the limiter, the in-memory stores and the configuration.
 * The admin key is {@link #ADMIN_KEY}; callers are added by each test with {@link #seed}.
 */
@TestConfiguration
@Import({UsageLimiter.class, ResearchTasks.class, JobService.class, MemoryClientStore.class, MemoryJobStore.class,
        MemoryUsageLedger.class, OpsAlerts.class})
@EnableConfigurationProperties({AccessProperties.class, ResearchProperties.class, JobsProperties.class,
        OpsProperties.class})
public class WebTestConfig {

    public static final String TEST_KEY = "test-key";
    public static final String TEST_KEY_SHA256 = "62af8704764faf8ea82fc61ce9c4c3908b6cb97d463a634e9e587d7c885db0ef";
    public static final String OTHER_KEY = "other-key";
    public static final String OTHER_KEY_SHA256 = "580843d03d2216ff1a275d0991bad66e4d1af871171d929e9de604b7959f9bca";
    public static final String ADMIN_KEY = "admin-key";
    public static final String ADMIN_KEY_SHA256 = "69a5265506c94c77b787a7d7377b7685a0eff82e33920a71e7ee22cd6154953e";

    /** Property that sets the admin key, required when access is enabled. */
    public static final String ADMIN_KEY_PROPERTY = "access.admin-key-sha256=" + ADMIN_KEY_SHA256;

    /** Adds a caller unless it exists. */
    public static void seed(ClientStore clients, String id, String keySha256, int requestsPerMinute,
            int maxConcurrent, double dailyBudgetUsd) {
        if (clients.find(id).isEmpty()) {
            clients.insert(new ApiClient(id, keySha256, requestsPerMinute, maxConcurrent, dailyBudgetUsd, true,
                    Instant.parse("2026-12-01T00:00:00Z")));
        }
    }
}
