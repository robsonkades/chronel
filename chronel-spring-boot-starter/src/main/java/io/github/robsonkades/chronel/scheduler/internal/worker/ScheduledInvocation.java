package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.TaskScheduler;

import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.metrics.ChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * Keep the lease and worker slot until the handler actually exits, even on an async scheduler.
 */
final class ScheduledInvocation implements Runnable {
    /**
     * Reports scheduler rejection and start timeouts by definition name.
     */
    private static final Logger LOG = LoggerFactory.getLogger(ScheduledInvocation.class);
    /**
     * Dispatches the managed handler on the host scheduler thread.
     */
    private final TaskRegistry registry;
    /**
     * Claim retained until the external invocation has returned.
     */
    private final Claim claim;
    /**
     * Pool instrumentation shared with directly executed tasks.
     */
    private final ChronelMetrics.Pool metrics;
    /**
     * Resolves once when either cancellation or a runner wins the handoff.
     */
    private final CountDownLatch startDecision = new CountDownLatch(1);
    /**
     * Completion observed by the worker, including a failed ownership check or exception.
     */
    private final CompletableFuture<Boolean> finished = new CompletableFuture<>();
    /**
     * Admission and lease check performed on the actual execution thread.
     */
    private final BooleanSupplier mayStart;
    /**
     * Records cancellation that won the race with startup.
     */
    private volatile boolean cancelled;
    /**
     * Thread currently executing the handoff, guarded by the invocation monitor.
     */
    private @Nullable Thread runner;

    /**
     * Creates an uninstrumented invocation without an extra lease check.
     *
     * @param registry local task definitions and payload codecs
     * @param claim    attempt identified by its key and ownership token
     */
    ScheduledInvocation(final TaskRegistry registry, final Claim claim) {
        this(registry, claim, NoOpChronelMetrics.INSTANCE, () -> true);
    }

    /**
     * Coordinates admission, invocation and completion across the worker and host threads.
     *
     * @param registry local task definitions and payload codecs
     * @param claim    attempt identified by its key and ownership token
     * @param metrics  instrumentation for the destination pool
     * @param mayStart last ownership and lifecycle check before dispatch
     */
    ScheduledInvocation(
            final TaskRegistry registry,
            final Claim claim,
            final ChronelMetrics.Pool metrics,
            final BooleanSupplier mayStart
    ) {
        this.mayStart = mayStart;
        this.metrics = metrics;
        this.registry = registry;
        this.claim = claim;
    }

    /**
     * Hands off to the host scheduler while the worker retains the lease.
     * Cancellation and handler startup compete under one lock. Once execution has
     * started the caller must wait for the handler, even after interruption.
     *
     * @param scheduler    host scheduler selected for this definition
     * @param startTimeout maximum wait for a queued invocation to start
     * @return true on normal completion, false if the handler never started
     * @throws CompletionException if the handler failed
     */
    boolean invoke(final TaskScheduler scheduler, final Duration startTimeout) {
        if (Thread.interrupted() || cancelled) {
            return false;
        }
        final ScheduledFuture<?> future;
        try {
            future = scheduler.schedule(this, scheduler.getClock().instant());
        } catch (final RuntimeException rejection) {
            if (cancelled) {
                return false;
            }
            if (cancelPending()) {
                metrics.rejected(claim.key().name());
                LOG.warn("Scheduler rejected {} ({})", claim.key().name(), rejection.getClass().getName());
                return false;
            }
            // An inline scheduler may have started the handler before reporting an error.
            return finished.join();
        }
        try {
            if (!startDecision.await(startTimeout.toMillis(), TimeUnit.MILLISECONDS) && cancelPending()) {
                future.cancel(false);
                LOG.warn("Scheduler did not start {} within {}", claim.key().name(), startTimeout);
                return false;
            }
            if (cancelled) {
                future.cancel(false);
                return false;
            }
            return finished.get();
        } catch (final InterruptedException interrupted) {
            if (cancelPending()) {
                future.cancel(false);
                return false;
            }
            interruptRunner();
            return finished.join();
        } catch (final ExecutionException failure) {
            throw new CompletionException(failure.getCause());
        }
    }

    /**
     * Cancels a queued handoff without interrupting a running handler.
     *
     * @return true if cancellation won or had already won
     */
    synchronized boolean cancelPending() {
        if (startDecision.getCount() == 0) {
            return cancelled;
        }
        cancelled = true;
        startDecision.countDown();
        return true;
    }

    /**
     * Identifies calls from the thread executing the external handoff.
     *
     * @param thread potential shutdown caller
     * @return whether the supplied thread is the current runner
     */
    synchronized boolean runsOn(final Thread thread) {
        return runner == thread;
    }

    /**
     * Forwards an interruption to the active host thread while its identity is stable.
     */
    private synchronized void interruptRunner() {
        if (runner != null) {
            runner.interrupt();
        }
    }

    /**
     * Competes with cancellation for the right to start, then checks the lease on the host thread.
     * Publishes success, failure or refusal to the worker waiting for this invocation.
     */
    @Override
    public void run() {
        synchronized (this) {
            if (cancelled || startDecision.getCount() == 0) {
                return;
            }
            runner = Thread.currentThread();
            startDecision.countDown();
        }
        try {
            // The lease check may access the database. Never hold the handoff lock across it.
            if (!mayStart.getAsBoolean()) {
                finished.complete(false);
                return;
            }
            metrics.execute(registry, claim);
            finished.complete(true);
        } catch (final Throwable failure) {
            finished.completeExceptionally(failure);
        } finally {
            synchronized (this) {
                runner = null;
            }
        }
    }
}
