package com.researchagents.agent;

import com.researchagents.api.dto.Usage;
import java.util.concurrent.atomic.DoubleAdder;

/**
 * Adds up the estimated cost of every model call made while it is open, whether or not the work succeeds. A run
 * that fails returns no {@link Usage}, but the calls it made before failing were still paid for.
 *
 * <p>{@link CostCalculator} reports each response here. The meter follows the work into threads created while it is
 * open, such as the coordinator's virtual threads. A call that never returned a response cannot be counted.
 */
public final class CostMeter implements AutoCloseable {

    private static final InheritableThreadLocal<CostMeter> CURRENT = new InheritableThreadLocal<>();

    private final CostMeter outer = CURRENT.get();
    private final DoubleAdder total = new DoubleAdder();

    private CostMeter() {
    }

    /** Starts measuring the work of this thread and of the threads it creates. Close it on the same thread. */
    public static CostMeter start() {
        CostMeter meter = new CostMeter();
        CURRENT.set(meter);
        return meter;
    }

    static void add(double usd) {
        CostMeter meter = CURRENT.get();
        if (meter != null) {
            meter.total.add(usd);
        }
    }

    /** Estimated cost so far (USD). */
    public double totalUsd() {
        return Usage.roundUsd(total.sum());
    }

    @Override
    public void close() {
        if (outer == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(outer);
        }
    }
}
