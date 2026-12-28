package com.researchagents.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.anthropic.models.beta.messages.BetaUsage;
import com.researchagents.access.UsageLimiter;
import com.researchagents.agent.AgentException;
import com.researchagents.agent.CostCalculator;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import com.researchagents.ops.OpsAlerts;
import com.researchagents.ops.OpsProperties;
import com.researchagents.store.MemoryUsageLedger;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class ResearchTasksTest {

    private final OpsProperties ops = new OpsProperties(20.00, 80, "", Duration.ofHours(1));
    private final MemoryUsageLedger ledger = new MemoryUsageLedger();
    private final UsageLimiter limiter = new UsageLimiter(ledger, ops, new OpsAlerts(ops));
    private final CostCalculator costs = new CostCalculator(new ResearchProperties("model", 16_000,
            new ResearchProperties.Pricing(1, 5, 10), new ResearchProperties.Search(10, 5, true),
            new ResearchProperties.Coordinator(14, 4, 4, 1.00), new ResearchProperties.FactCheck(true),
            new ResearchProperties.Refinement(3, 8, 3, 3.50, "")));

    /** One model response with 100,000 input tokens: $0.10. */
    private Usage modelCall() {
        BetaUsage usage = mock(BetaUsage.class);
        when(usage.inputTokens()).thenReturn(100_000L);
        when(usage.outputTokens()).thenReturn(0L);
        when(usage.serverToolUse()).thenReturn(Optional.empty());
        return costs.usage(usage);
    }

    private void run(Supplier<Usage> work) {
        ResearchTasks.Task<Usage> task = new ResearchTasks.Task<>(ResearchTasks.Type.RESEARCH, 1.00, work,
                Function.identity());
        try (UsageLimiter.Permit permit = limiter.acquire(null, task.reserveUsd(), task.type().kind())) {
            task.runAndCharge(permit);
        }
    }

    private double spentByAll() {
        return ledger.spentByAll(Instant.EPOCH, Instant.now().plusSeconds(60));
    }

    @Test
    void aRunThatFailsAfterPayingForModelCallsCountsTowardTheGlobalBudget() {
        assertThatThrownBy(() -> run(() -> {
            modelCall();
            throw new AgentException("no text");
        })).isInstanceOf(AgentException.class);

        assertThat(spentByAll()).isEqualTo(0.10);
    }

    @Test
    void aSuccessfulRunIsCountedOnce() {
        run(this::modelCall);

        assertThat(spentByAll()).isEqualTo(0.10);
    }

    @Test
    void aFailedStepInsideASuccessfulRunIsAbsorbedAndNotChargedToTheCaller() {
        UsageLimiter.Permit permit = mock(UsageLimiter.Permit.class);
        new ResearchTasks.Task<>(ResearchTasks.Type.RESEARCH, 1.00, () -> {
            modelCall(); // paid for, but its agent failed: not part of the result
            return modelCall();
        }, Function.<Usage>identity()).runAndCharge(permit);

        verify(permit).charge(0.10);
        verify(permit).absorb(0.10);
    }
}
