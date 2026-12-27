package io.github.robsonkades.chronel.scheduler.internal.metrics;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * Lazily creates task meters keyed by definition and resolved scheduler. Instance
 * identifiers and payloads never contribute tags, so new submissions reuse meters.
 */
public final class MicrometerChronelMetrics implements ChronelMetrics {
    /**
     * Reports instrumentation errors without including payloads.
     */
    private static final Logger LOG = LoggerFactory.getLogger(MicrometerChronelMetrics.class);

    /**
     * Destination registry for worker, pool and task meters.
     */
    private final MeterRegistry meters;
    /**
     * Number of expired attempts recovered by this application.
     */
    private final Counter recovered;
    /**
     * Retains gauge targets across worker restarts, indexed by scheduler name.
     */
    private final Map<String, PoolMeters> pools = new ConcurrentHashMap<>();

    /**
     * Initializes the worker-wide recovery counter. Pool and task meters are created on demand.
     *
     * @param meters application meter registry
     */
    public MicrometerChronelMetrics(final MeterRegistry meters) {
        this.meters = meters;
        recovered = meters.counter("chronel.tasks.recovered");
    }

    /**
     * Isolates meter failures from the outcome of a task attempt.
     *
     * @param measurement instrumentation call to attempt
     */
    private static void record(final Runnable measurement) {
        try {
            measurement.run();
        } catch (final RuntimeException failure) {
            LOG.warn("Could not record Chronel metric ({})", failure.getClass().getName());
        }
    }

    @Override
    public Pool pool(final String scheduler, final IntSupplier capacity) {
        // Keep the gauge targets alive across SmartLifecycle stop/start cycles.
        return pools.computeIfAbsent(scheduler, name -> new PoolMeters(meters, name, capacity));
    }

    // Instrumentation must never turn a committed acquisition or an unstarted task into a failure.

    @Override
    public void recovered(final int count) {
        record(() -> recovered.increment(count));
    }

    /**
     * Groups acquisition timing and capacity gauges for one resolved scheduler.
     */
    private static final class PoolMeters implements Pool {
        /**
         * Registry shared with the child task meters.
         */
        private final MeterRegistry meters;
        /**
         * Scheduler tag applied to this pool and all its definitions.
         */
        private final Tags tags;
        /**
         * Duration of acquisition calls, independent of handler execution.
         */
        private final Timer acquisition;
        /**
         * Number of handlers executing on this scheduler.
         */
        private final AtomicInteger active = new AtomicInteger();
        /**
         * Stable meter sets keyed by definition name within this scheduler.
         */
        private final Map<String, TaskMeters> tasks = new ConcurrentHashMap<>();

        /**
         * Registers pool gauges. Available capacity is floored at zero.
         *
         * @param meters   application meter registry
         * @param name     resolved scheduler name
         * @param capacity current pool size or the configured worker budget
         */
        PoolMeters(final MeterRegistry meters, final String name, final IntSupplier capacity) {
            this.meters = meters;
            tags = Tags.of("scheduler", name);
            acquisition = meters.timer("chronel.acquisition.duration", tags);
            meters.gauge("chronel.pool.active", tags, active);
            Gauge.builder("chronel.pool.capacity", capacity::getAsInt).tags(tags).register(meters);
            Gauge
                    .builder("chronel.pool.available", () -> Math.max(0, capacity.getAsInt() - active.get()))
                    .tags(tags)
                    .register(meters);
        }

        /**
         * Reuses meters for every instance of a definition on this scheduler.
         *
         * @param name registered definition name
         * @return meters tagged with the scheduler and task names
         */
        private TaskMeters task(final String name) {
            return tasks.computeIfAbsent(name, key -> new TaskMeters(meters, tags.and("task", key)));
        }

        @Override
        public void acquired(final long elapsedNanos) {
            record(() -> acquisition.record(elapsedNanos, TimeUnit.NANOSECONDS));
        }

        @Override
        public void rejected(final String name) {
            record(() -> task(name).rejected.increment());
        }

        @Override
        public void timedOut(final String name) {
            record(() -> task(name).timeouts.increment());
        }

        @Override
        public void execute(final TaskRegistry registry, final Claim claim) throws Exception {
            final TaskMeters task;
            try {
                task = task(claim.key().name());
                task.recordStart(claim);
            } catch (final RuntimeException failure) {
                LOG.warn("Could not record task start ({})", failure.getClass().getName());
                registry.execute(claim);
                return;
            }

            active.incrementAndGet();
            task.active.incrementAndGet();
            final var start = System.nanoTime();
            boolean success = false;
            try {
                registry.execute(claim);
                success = true;
            } finally {
                final var elapsed = System.nanoTime() - start;
                task.active.decrementAndGet();
                active.decrementAndGet();
                final var duration = success ? task.success : task.failure;
                record(() -> duration.record(elapsed, TimeUnit.NANOSECONDS));
            }
        }
    }

    /**
     * Per-definition measurements that exclude database completion time from execution timers.
     */
    private static final class TaskMeters {
        /**
         * Handlers currently executing for this definition and scheduler.
         */
        private final AtomicInteger active = new AtomicInteger();
        /**
         * Time spent decoding and invoking attempts that returned normally.
         */
        private final Timer success;
        /**
         * Time spent on attempts that failed during decoding or invocation.
         */
        private final Timer failure;
        /**
         * Nonnegative difference between the eligible time and handler start.
         */
        private final Timer delay;
        /**
         * Starts following one or more failures of the same occurrence.
         */
        private final Counter retries;
        /**
         * Handoffs rejected before execution by the target scheduler.
         */
        private final Counter rejected;
        /** Execution deadlines reached, independently of the eventual handler outcome. */
        private final Counter timeouts;

        /**
         * Registers both execution outcomes under the same definition and scheduler.
         *
         * @param meters application meter registry
         * @param tags   task and scheduler dimensions
         */
        TaskMeters(final MeterRegistry meters, final Tags tags) {
            meters.gauge("chronel.tasks.active", tags, active);
            success = meters.timer("chronel.tasks.execution", tags.and("outcome", "success"));
            failure = meters.timer("chronel.tasks.execution", tags.and("outcome", "failure"));
            delay = meters.timer("chronel.tasks.delay", tags);
            retries = meters.counter("chronel.tasks.retries", tags);
            rejected = meters.counter("chronel.tasks.rejected", tags);
            timeouts = meters.counter("chronel.tasks.timeouts", tags);
        }

        /**
         * Measures dispatch delay against the JVM clock and counts retries once per start.
         *
         * @param claim attempt identified by its key and ownership token
         */
        void recordStart(final Claim claim) {
            final var late = Duration.between(claim.executionTime(), Instant.now());
            delay.record(Math.max(0, TimeUnit.NANOSECONDS.convert(late)), TimeUnit.NANOSECONDS);
            if (claim.failures() > 0) {
                retries.increment();
            }
        }
    }
}
