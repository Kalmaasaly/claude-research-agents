package com.researchagents.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class CostMeterTest {

    @Test
    void addsUpTheCallsOfThisThreadAndOfTheVirtualThreadsItStarts() {
        try (CostMeter meter = CostMeter.start()) {
            CostMeter.add(0.10);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                CompletableFuture.allOf(
                        CompletableFuture.runAsync(() -> CostMeter.add(0.20), executor),
                        CompletableFuture.runAsync(() -> CostMeter.add(0.30), executor)).join();
            }
            assertThat(meter.totalUsd()).isEqualTo(0.60);
        }
    }

    @Test
    void countsNothingOnceClosed() {
        CostMeter meter = CostMeter.start();
        meter.close();
        CostMeter.add(0.10);

        assertThat(meter.totalUsd()).isZero();
    }
}
