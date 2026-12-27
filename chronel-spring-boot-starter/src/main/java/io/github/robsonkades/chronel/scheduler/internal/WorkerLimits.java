package io.github.robsonkades.chronel.scheduler.internal;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;

/** Admission budgets shared by the workers of a single registry, including across restarts. */
public final class WorkerLimits {
    /** Maximum simultaneous renewal transactions per registry. */
    private final int renewalConcurrency;
    /** Fair shared admission for initial verification and periodic renewal. */
    private final Semaphore renewals;
    /** Maximum number of expiry candidates per transaction. */
    private final int recoveryBatchSize;
    /** Inclusive upper bound on extra retry delay. */
    private final long retryJitterMillis;
    /** Only explicitly configured task names have an execution timeout. */
    private final Map<String, Duration> timeouts;
    /** Per-row reservation made before the JDBC read. */
    private final int maxPayloadChars;
    /** Shared budget in UTF-16 code units. Zero disables accounting. */
    private final long payloadBudget;
    /** Outstanding reservations plus actual payload charges, guarded by this instance. */
    private long reserved;

    /**
     * Binds limits once for the lifetime of a task registry.
     *
     * @param environment host application settings
     * @param maxPayloadChars validated maximum serialized payload size
     * @throws ChronelConfigurationException if the limits are inconsistent
     */
    public WorkerLimits(final Environment environment, final int maxPayloadChars) {
        final var binder = Binder.get(environment);
        renewalConcurrency = binder.bind("chronel.renewal-concurrency", Integer.class).orElse(4);
        recoveryBatchSize = binder.bind("chronel.recovery-batch-size", Integer.class).orElse(32);
        if (renewalConcurrency < 1 || recoveryBatchSize < 1) {
            throw new ChronelConfigurationException(
                    "chronel.renewal-concurrency and chronel.recovery-batch-size must be positive");
        }
        renewals = new Semaphore(renewalConcurrency, true);
        final var jitter = binder.bind("chronel.retry-jitter", Duration.class).orElse(Duration.ZERO);
        if (jitter.isNegative() || jitter.compareTo(Duration.ofMillis(Long.MAX_VALUE)) >= 0
                || jitter.getNano() % 1_000_000 != 0) {
            throw new ChronelConfigurationException(
                    "chronel.retry-jitter must be a non-negative whole number of milliseconds");
        }
        retryJitterMillis = jitter.toMillis();
        timeouts = Map.copyOf(binder
                .bind("chronel.execution-timeouts", Bindable.mapOf(String.class, Duration.class))
                .orElse(Map.of()));
        for (final var timeout : timeouts.values()) {
            if (timeout.compareTo(Duration.ofMillis(1)) < 0) {
                throw new ChronelConfigurationException("chronel.execution-timeouts must be at least 1 ms");
            }
        }
        this.maxPayloadChars = maxPayloadChars;
        payloadBudget = binder.bind("chronel.payload.max-in-flight-chars", Long.class).orElse(0L);
        if (payloadBudget != 0 && payloadBudget < maxPayloadChars) {
            throw new ChronelConfigurationException(
                    "chronel.payload.max-in-flight-chars must be zero or at least chronel.payload.max-chars");
        }
    }

    /**
     * Bounds the number of renewal drainers.
     *
     * @return maximum concurrent renewals
     */
    public int renewalConcurrency() {
        return renewalConcurrency;
    }

    /**
     * Coordinates multiple workers before entering JDBC.
     *
     * @return the shared renewal permits
     */
    public Semaphore renewals() {
        return renewals;
    }

    /**
     * Bounds a single expiry transaction.
     *
     * @return maximum candidate count
     */
    public int recoveryBatchSize() {
        return recoveryBatchSize;
    }

    /**
     * Controls the optional spread of retry times.
     *
     * @return maximum additional milliseconds
     */
    public long retryJitterMillis() {
        return retryJitterMillis;
    }

    /**
     * Resolves the execution budget independently of the lease duration.
     *
     * @param name registered task name
     * @return timeout in nanoseconds, or zero if unlimited
     */
    public long timeoutNanos(final String name) {
        return TimeUnit.NANOSECONDS.convert(timeouts.getOrDefault(name, Duration.ZERO));
    }

    /**
     * Allows workers to skip payload accounting when disabled.
     *
     * @return whether the shared character budget is enabled
     */
    public boolean payloadBounded() {
        return payloadBudget != 0;
    }

    /**
     * Reserves for the largest valid payload before JDBC materializes the page.
     *
     * @param requested requested page size
     * @return admitted page size, possibly zero
     */
    public int reserve(final int requested) {
        if (payloadBudget == 0) {
            return requested;
        }
        synchronized (this) {
            final int count = (int) Math.min(requested, Math.max(0, payloadBudget - reserved) / maxPayloadChars);
            reserved += (long) count * maxPayloadChars;
            return count;
        }
    }

    /**
     * Returns the actual payload charge after completion or aborted dispatch.
     *
     * @param claim attempt leaving the active population
     */
    public void release(final Claim claim) {
        adjust(0, -claim.payload().length());
    }

    /**
     * Replaces conservative reservations with actual charges, including oversized external rows.
     *
     * @param reservations number of reserved rows to return
     * @param retainedChars signed change in actual retained characters
     */
    public void adjust(final int reservations, final long retainedChars) {
        if (payloadBudget != 0) {
            synchronized (this) {
                reserved += retainedChars - (long) reservations * maxPayloadChars;
            }
        }
    }
}
