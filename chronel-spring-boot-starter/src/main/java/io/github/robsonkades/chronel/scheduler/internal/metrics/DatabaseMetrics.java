package io.github.robsonkades.chronel.scheduler.internal.metrics;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.ToLongFunction;

import io.micrometer.core.instrument.MeterRegistry;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway.QueueCounts;

/**
 * Scrapes read a single cached snapshot and never borrow a JDBC connection.
 */
public final class DatabaseMetrics implements SmartLifecycle {
    /**
     * Reports sampling failures without terminating the periodic job.
     */
    private static final Logger LOG = LoggerFactory.getLogger(DatabaseMetrics.class);

    /**
     * Reads totals across the whole queue, including names unknown to this node.
     */
    private final TaskGateway gateway;
    /**
     * Delay between finishing one refresh and starting the next.
     */
    private final Duration interval;
    /**
     * Latest successful counts, cleared on failure or shutdown.
     */
    private volatile @Nullable QueueCounts snapshot;
    /**
     * Single sampling executor for the current lifecycle, absent while stopped.
     */
    private @Nullable ScheduledExecutorService sampler;

    /**
     * Registers gauges backed by an asynchronously refreshed snapshot.
     *
     * @param meters   application meter registry
     * @param gateway  queue operations bound to the application's data source
     * @param interval delay between attempts to refresh the counts
     */
    public DatabaseMetrics(final MeterRegistry meters, final TaskGateway gateway, final Duration interval) {
        this.gateway = gateway;
        this.interval = interval;
        meters.gauge("chronel.tasks.pending", this, source -> source.read(QueueCounts::pending));
        meters.gauge("chronel.tasks.overdue", this, source -> source.read(QueueCounts::overdue));
        meters.gauge("chronel.tasks.paused", this, source -> source.read(QueueCounts::paused));
    }

    /**
     * Reads one gauge without performing database work on the scrape thread.
     *
     * @param value projection of one queue count
     * @return the selected count or {@link Double#NaN} while no sample is available
     */
    private double read(final ToLongFunction<QueueCounts> value) {
        final var current = snapshot;
        return current == null ? Double.NaN : value.applyAsLong(current);
    }

    /**
     * Starts a single sampler with an immediate first read. Further reads wait the configured delay.
     */
    @Override
    public synchronized void start() {
        if (sampler == null) {
            final var executor = Executors.newSingleThreadScheduledExecutor(Thread
                    .ofVirtual()
                    .name("chronel-metrics")
                    .factory());
            sampler = executor;
            executor.scheduleWithFixedDelay(
                    () -> refresh(executor),
                    0,
                    TimeUnit.NANOSECONDS.convert(interval),
                    TimeUnit.NANOSECONDS
            );
        }
    }

    /**
     * Publishes the result only if the executor still owns this lifecycle.
     *
     * @param source executor that initiated the refresh
     */
    private void refresh(final ScheduledExecutorService source) {
        QueueCounts counts = null;
        try {
            counts = gateway.queueCounts();
        } catch (final RuntimeException failure) {
            if (!source.isShutdown()) {
                LOG.warn("Could not refresh Chronel queue metrics ({})", failure.getClass().getName());
            }
        }
        synchronized (this) {
            if (sampler == source) {
                snapshot = counts;
            }
        }
    }

    /**
     * Cancels the current sampler and clears its cached counts so stale values cannot survive a restart.
     */
    @Override
    public synchronized void stop() {
        if (sampler != null) {
            sampler.shutdownNow();
            sampler = null;
            snapshot = null;
        }
    }

    /**
     * Reports whether a sampler is installed.
     *
     * @return true from startup until the sampler is detached
     */
    @Override
    public synchronized boolean isRunning() {
        return sampler != null;
    }
}
