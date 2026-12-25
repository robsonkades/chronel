package io.github.robsonkades.chronel.scheduler.internal.metrics;

import java.util.function.IntSupplier;

import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * Passes work straight to the registry when monitoring is disabled or unavailable.
 */
public enum NoOpChronelMetrics implements ChronelMetrics, ChronelMetrics.Pool {
    /**
     * Shared stateless implementation used for every uninstrumented pool.
     */
    INSTANCE;

    @Override
    public Pool pool(final String scheduler, final IntSupplier capacity) {
        return this;
    }

    @Override
    public void recovered(final int count) {
    }

    @Override
    public void acquired(final long elapsedNanos) {
    }

    @Override
    public void rejected(final String task) {
    }

    @Override
    public void execute(final TaskRegistry registry, final Claim claim) throws Exception {
        registry.execute(claim);
    }
}
