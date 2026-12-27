package io.github.robsonkades.chronel.scheduler.internal.metrics;

import java.util.function.IntSupplier;

import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * Worker instrumentation. One pool is shared by all aliases of the same scheduler.
 */
public interface ChronelMetrics {
    /**
     * Returns the instrumentation shared by all handlers using a scheduler.
     *
     * @param scheduler resolved scheduler name
     * @param capacity  current pool size or the worker limit for an unbounded scheduler
     * @return meters for this pool
     */
    Pool pool(final String scheduler, final IntSupplier capacity);

    /**
     * Counts expired attempts after the recovery transaction commits.
     *
     * @param count number of attempts recovered
     */
    void recovered(final int count);

    /**
     * Events on the pool and the handler thread, excluding transaction completion from handler time.
     */
    interface Pool {
        /**
         * Records a poll, including empty results and failed database calls.
         *
         * @param elapsedNanos time spent acquiring work in nanoseconds
         */
        void acquired(final long elapsedNanos);

        /**
         * Counts a scheduling rejection before a handler started.
         *
         * @param task definition name used as the meter tag
         */
        void rejected(final String task);

        /**
         * Records the first execution deadline crossing, even if the handler keeps running.
         *
         * @param task registered task name
         */
        default void timedOut(final String task) {
        }

        /**
         * Runs the handler exactly once on the calling thread, preserving its outcome
         * even when the monitoring backend cannot record a measurement.
         *
         * @param registry registry that decodes the payload and calls the handler
         * @param claim    current attempt
         * @throws Exception if decoding or invocation fails
         */
        void execute(final TaskRegistry registry, final Claim claim) throws Exception;
    }
}
