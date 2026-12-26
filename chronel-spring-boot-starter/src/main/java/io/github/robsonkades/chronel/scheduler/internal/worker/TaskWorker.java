package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import io.github.robsonkades.uuidv7.UUIDv7;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.Ordered;

import io.github.robsonkades.chronel.scheduler.ChronelProperties;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.metrics.ChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * Owns the polling and lease lifecycle for one application instance.
 * Each admitted claim keeps its worker slot through handler execution and database
 * completion. Shutdown closes admission and drains running jobs before releasing resources.
 */
public final class TaskWorker implements SmartLifecycle, ApplicationListener<ContextClosedEvent>, Ordered {
    /**
     * Records lifecycle, lease and dispatch failures without logging the task payload.
     */
    private static final Logger LOG = LoggerFactory.getLogger(TaskWorker.class);
    /**
     * Runs each worker state transition in its own transaction.
     */
    private final TaskStore store;
    /**
     * Maps claimed names to the local handler definitions.
     */
    private final TaskRegistry registry;
    /**
     * Validated limits, retry policy and lifecycle timing.
     */
    private final ChronelProperties properties;
    /**
     * Interrupts idle waits when local state changes.
     */
    private final PollSignal signal;
    /**
     * Resolves host scheduler identities before polling begins.
     */
    private final SchedulerResolver resolver;
    /**
     * Optional instrumentation for pools, attempts and recovery.
     */
    private final ChronelMetrics metrics;
    /**
     * Creates a virtual thread per admitted claim, including external scheduler handoffs.
     */
    private final ThreadFactory taskThreads = Thread.ofVirtual().name("chronel-task-", 1).factory();
    /**
     * Worker identity shared by this instance's acquisitions.
     */
    private final UUID worker = UUIDv7.randomUUID();
    /**
     * Claims holding a slot until their completion path exits.
     */
    private final Map<Claim, Execution> active = new ConcurrentHashMap<>();
    /**
     * Tokens with a periodic heartbeat already in progress.
     */
    private final Set<UUID> renewing = ConcurrentHashMap.newKeySet();
    /**
     * Current execution cycle, or {@code null} before startup and after draining.
     */
    private volatile @Nullable Cycle current;

    /**
     * Admission and shutdown state for a single start of the worker.
     */
    private enum Phase {
        /**
         * Polling and dispatch may admit new claims.
         */
        RUNNING,
        /**
         * Admission is closed while running handlers retain their leases.
         */
        QUIESCING,
        /**
         * Shutdown is joining active attempts and terminating executors.
         */
        DRAINING
    }

    /**
     * Each start owns its executors. A stopped cycle can never submit into its replacement.
     */
    private static final class Cycle {
        /**
         * Dedicated timer threads for polling, heartbeat scans and expiry recovery.
         */
        private final ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(3, Thread.ofPlatform().name("chronel-timer-", 1).factory());
        /**
         * Executes potentially blocking renewal calls independently of the scan timer.
         */
        private final ExecutorService heartbeats = Executors.newVirtualThreadPerTaskExecutor();
        /**
         * Whether the configured gateway supports the requested grouped acknowledgements.
         */
        private final boolean batchCompletions;
        /**
         * Disjoint groups of task names visited by the polling loop.
         */
        private final List<SchedulerPool.Selection> selections;
        /**
         * Admission state shared by the poller and shutdown callers.
         */
        private volatile Phase phase = Phase.RUNNING;
        /**
         * Index of the next selection to try, advanced after every probe.
         */
        private int cursor;

        /**
         * Allocates independent timers for one start of this worker.
         *
         * @param batchCompletions whether to group successful attempts
         * @param selections       prepared acquisition groups
         */
        private Cycle(final boolean batchCompletions, final List<SchedulerPool.Selection> selections) {
            this.batchCompletions = batchCompletions;
            this.selections = selections;
            timers.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        }

        /**
         * Stops both executors after startup fails.
         */
        void shutdown() {
            timers.shutdown();
            heartbeats.shutdown();
        }
    }

    /**
     * A rejected handoff releases its claim without consuming an attempt.
     */
    private enum Attempt {
        /**
         * The synchronous handler returned normally.
         */
        SUCCEEDED,
        /**
         * Decoding or invoking the handler failed.
         */
        FAILED,
        /**
         * Admission failed before the handler could start.
         */
        NOT_STARTED
    }

    /**
     * Tracks one admitted claim through dispatch, lease checks and completion.
     */
    private final class Execution {
        /**
         * Lifecycle that admitted this execution.
         */
        private final Cycle cycle;
        /**
         * Virtual thread responsible for the attempt and its database acknowledgement.
         */
        private final Thread thread;
        /**
         * Pending or running handoff, absent for direct execution.
         */
        private final @Nullable ScheduledInvocation scheduled;
        /**
         * Whether ownership loss may still interrupt handler work. Guarded by this execution.
         */
        private boolean handling = true;
        /**
         * Suppresses acknowledgement if the handler synchronously destroyed its own context.
         */
        private volatile boolean contextClosedByHandler;
        /**
         * Fixed first-start deadline measured from before acquisition, independent of periodic renewals.
         */
        private final long validateAfter;
        /**
         * Next periodic renewal deadline in monotonic nanoseconds.
         */
        private long renewAfter;

        /**
         * Builds the execution before exposing it to the heartbeat and shutdown paths.
         *
         * @param cycle      lifecycle that owns this work
         * @param claim      attempt identified by its key and ownership token
         * @param selection  task group and its scheduler capacity
         * @param group      shared success batch, or {@code null} for individual completion
         * @param renewAfter first lease check deadline in monotonic nanoseconds
         */
        Execution(final Cycle cycle, final Claim claim, final SchedulerPool.Selection selection, final @Nullable CompletionGroup group, final long renewAfter) {
            this.validateAfter = renewAfter;
            this.renewAfter = renewAfter;
            this.cycle = cycle;
            final var pool = selection.pool();
            scheduled = pool.scheduler() == null ? null : new ScheduledInvocation(registry, claim, pool.metrics(), () -> mayStart(claim));
            thread = taskThreads.newThread(() -> run(this, claim, group, selection));
        }

        // Include acquisition, dispatch and any time spent queued in the host scheduler.
        // A periodic heartbeat may move renewAfter, but must never move this first-start check.

        /**
         * Rechecks ownership after a slow grant or handoff and rejects a renewal that took a full lease.
         *
         * @param claim attempt identified by its key and ownership token
         * @return whether the handler may start in the current lifecycle
         */
        boolean mayStart(final Claim claim) {
            if (cycle.phase != Phase.RUNNING) {
                return false;
            }
            final var start = System.nanoTime();
            if (start - validateAfter < 0) {
                return true;
            }
            try {
                return store.renew(claim) && cycle.phase == Phase.RUNNING && System.nanoTime() - start < TimeUnit.NANOSECONDS.convert(properties.leaseDuration());
            } catch (final RuntimeException failure) {
                LOG.error("Could not verify the lease before starting {} ({})", claim.key().name(), failure.getClass().getName());
                return false;
            }
        }

        /**
         * Recognizes both the coordinating thread and any host scheduler thread.
         *
         * @param caller thread requesting shutdown
         * @return whether this attempt is running on the caller
         */
        boolean runsOn(final Thread caller) {
            return thread == caller || (scheduled != null && scheduled.runsOn(caller));
        }

        /**
         * Prevents an outstanding host scheduler submission from starting.
         */
        void cancelPending() {
            if (scheduled != null) {
                scheduled.cancelPending();
            }
        }

        /**
         * Marks the boundary after which an ownership change must not interrupt commit cleanup.
         */
        synchronized void handlerFinished() {
            handling = false;
        }

        // Renewals continue through completion. A renewal can see our own commit release the
        // token while the driver is still cleaning up the connection on this thread.

        /**
         * Interrupts an active handler or its handoff coordinator when the lease is lost.
         */
        synchronized void ownershipLost() {
            if (handling) {
                thread.interrupt();
            }
        }
    }

    /**
     * Builds a worker whose timers and scheduler selections are initialized on startup.
     *
     * @param store      worker transaction boundary
     * @param registry   local task definitions and payload codecs
     * @param properties validated worker settings
     * @param signal     local notification shared by producers and the polling loop
     * @param beans      application bean factory
     * @param metrics    instrumentation for this worker
     */
    public TaskWorker(
            final TaskStore store,
            final TaskRegistry registry,
            final ChronelProperties properties,
            final PollSignal signal,
            final ConfigurableListableBeanFactory beans,
            final ChronelMetrics metrics
    ) {
        this.metrics = metrics;
        this.resolver = new SchedulerResolver(beans);
        this.store = store;
        this.registry = registry;
        this.properties = properties;
        this.signal = signal;
    }

    /**
     * Resolves pools, publishes membership and registers missing static recurrences before scheduling
     * polling and lease maintenance. Repeated starts and empty definition sets leave the worker unchanged.
     */
    @Override
    public synchronized void start() {
        if (current != null || registry.names().isEmpty()) {
            return;
        }
        final var selections = SchedulerPool.prepare(resolver, registry, store, metrics, properties.workers());
        final var batchCompletions = store.prepareWorker();
        new RecurringTaskRegistrar(store, registry).registerAll();
        final var cycle = new Cycle(batchCompletions, selections);
        current = cycle;
        try {
            final var delay = TimeUnit.NANOSECONDS.convert(properties.startupDelay());
            final var heartbeat = TimeUnit.NANOSECONDS.convert(properties.heartbeatInterval());
            // Scan twice per interval so even a claim admitted immediately after a scan
            // gets its first renewal by one heartbeat. Short jobs never need a renewal.
            final var scan = heartbeat / 2;
            cycle.timers.scheduleWithFixedDelay(() -> guarded(() -> renew(cycle, scan)), Math.addExact(delay, scan), scan, TimeUnit.NANOSECONDS);
            cycle.timers.scheduleWithFixedDelay(() -> guarded(() -> recover(cycle)), delay, heartbeat, TimeUnit.NANOSECONDS);
            cycle.timers.schedule(() -> poll(cycle), delay, TimeUnit.NANOSECONDS);
        } catch (final RuntimeException | Error failure) {
            closeAdmission(cycle);
            current = null;
            cycle.shutdown();
            throw failure;
        }
    }

    /**
     * Recovers an expiry page and signals the poller after the transaction returns.
     *
     * @param cycle lifecycle that owns this work
     */
    private void recover(final Cycle cycle) {
        if (cycle.phase != Phase.RUNNING) {
            return;
        }
        final var count = store.recover();
        if (count > 0) {
            signal.wake();
            metrics.recovered(count);
        }
    }

    // Only this loop admits new work. A completion can increase available capacity during acquisition.

    /**
     * Admits work from a single loop and adds jitter to idle waits to stagger competing nodes.
     *
     * @param cycle lifecycle that owns this work
     */
    private void poll(final Cycle cycle) {
        final var interval = properties.pollInterval().toMillis();
        while (cycle.phase == Phase.RUNNING) {
            try {
                final var available = properties.workers() - active.size();
                if (available > 0 && dispatchNext(cycle, available)) {
                    continue;
                }
                if (cycle.phase == Phase.RUNNING) {
                    final var jitter = ThreadLocalRandom.current().nextLong(1 + interval / 10);
                    signal.await(interval - jitter);
                }
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (final RuntimeException failure) {
                LOG.error("Could not poll for tasks ({})", failure.getClass().getName());
                try {
                    signal.await(Math.min(interval, 1000));
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * Rotates across selections until one returns a page or all have been visited.
     *
     * @param cycle     lifecycle that owns this work
     * @param available free worker slots
     * @return whether any claims were acquired
     */
    private boolean dispatchNext(final Cycle cycle, final int available) {
        // Rotate even when one selection always has a backlog.
        for (int i = 0; i < cycle.selections.size() && cycle.phase == Phase.RUNNING; i++) {
            final var selection = cycle.selections.get(cycle.cursor);
            cycle.cursor = (cycle.cursor + 1) % cycle.selections.size();
            final var renewAfter = System.nanoTime() + TimeUnit.NANOSECONDS.convert(properties.heartbeatInterval()) / 2;
            final var claims = selection.acquire(store, worker, Math.min(available, properties.batchSize()));
            if (!claims.isEmpty()) {
                dispatch(cycle, selection, claims, renewAfter);
                return true;
            }
        }
        return false;
    }

    /**
     * Dispatches a page and releases any tail that shutdown or thread startup prevented from running.
     *
     * @param cycle      lifecycle that owns this work
     * @param selection  task group and its scheduler capacity
     * @param claims     attempts from one acquisition
     * @param renewAfter first lease check deadline in monotonic nanoseconds
     */
    private void dispatch(final Cycle cycle, final SchedulerPool.Selection selection, final List<Claim> claims, final long renewAfter) {
        int started = 0;
        try {
            final var group = cycle.batchCompletions && claims.size() > 1 ? new CompletionGroup(claims.size()) : null;
            for (final var claim : claims) {
                if (!startClaim(cycle, selection, claim, group, renewAfter)) {
                    return;
                }
                started++;
            }
        } finally {
            if (started < claims.size()) {
                try {
                    for (final var unstarted : claims.subList(started, claims.size())) {
                        guarded(() -> store.releaseUnstarted(unstarted));
                    }
                } finally {
                    selection.released(claims.size() - started);
                }
            }
        }
    }

    // Admission and stop share the same lock so shutdown sees every started handler.

    /**
     * Serializes admission with shutdown. Dispatch owns the slot until the thread starts.
     *
     * @param cycle      lifecycle that owns this work
     * @param selection  task group and its scheduler capacity
     * @param claim      attempt identified by its key and ownership token
     * @param group      shared success batch, or {@code null} for individual completion
     * @param renewAfter first lease check deadline in monotonic nanoseconds
     * @return whether the attempt was admitted
     */
    private synchronized boolean startClaim(
            final Cycle cycle,
            final SchedulerPool.Selection selection,
            final Claim claim,
            final @Nullable CompletionGroup group,
            final long renewAfter
    ) {
        if (cycle.phase != Phase.RUNNING) {
            return false;
        }
        final var execution = new Execution(cycle, claim, selection, group, renewAfter);
        active.put(claim, execution);
        try {
            execution.thread.start();
            return true;
        } catch (final RuntimeException | Error failure) {
            active.remove(claim);
            throw failure;
        }
    }

    /**
     * Runs directly or hands off to the selected scheduler, distinguishing rejection from handler failure.
     *
     * @param execution local state of the admitted attempt
     * @param claim     attempt identified by its key and ownership token
     * @param pool      destination scheduler and its admission limits
     * @return the outcome that determines the database transition
     */
    private Attempt invoke(final Execution execution, final Claim claim, final SchedulerPool pool) {
        try {
            final var scheduler = pool.scheduler();
            if (scheduler == null) {
                if (!execution.mayStart(claim)) {
                    return Attempt.NOT_STARTED;
                }
                pool.metrics().execute(registry, claim);
                return Attempt.SUCCEEDED;
            }
            final var invocation = Objects.requireNonNull(execution.scheduled);
            return invocation.invoke(scheduler, properties.heartbeatInterval()) ? Attempt.SUCCEEDED : Attempt.NOT_STARTED;
        } catch (final Exception failure) {
            final var cause = failure instanceof CompletionException ? failure.getCause() : null;
            LOG.warn("Handler failed for {} ({})", claim.key().name(), (cause == null ? failure : cause).getClass().getName());
            return Attempt.FAILED;
        }
    }

    /**
     * Retains capacity through acknowledgement and signals the poller when the slot is released.
     *
     * @param execution local state of the admitted attempt
     * @param claim     attempt identified by its key and ownership token
     * @param group     shared success batch, or {@code null} for individual completion
     * @param selection task group and its scheduler capacity
     */
    private void run(final Execution execution, final Claim claim, final @Nullable CompletionGroup group, final SchedulerPool.Selection selection) {
        try {
            final var attempt = invoke(execution, claim, selection.pool());
            execution.handlerFinished();
            if (execution.contextClosedByHandler) {
                // An inline context.close() has already destroyed the transaction infrastructure.
                return;
            }
            if (attempt == Attempt.NOT_STARTED) {
                selection.pool().backoff(properties);
                guarded(() -> store.releaseUnstarted(claim));
                return;
            }
            final var succeeded = attempt == Attempt.SUCCEEDED;
            final var committed = succeeded && group != null ? group.complete(store, claim) : store.complete(claim, succeeded);
            if (!committed) {
                LOG.warn("Lost ownership before completing {}", claim.key().name());
            }
        } catch (final RuntimeException failure) {
            LOG.error("Could not confirm completion for {} ({})", claim.key().name(), failure.getClass().getName());
        } finally {
            selection.released(1);
            active.remove(claim);
            signal.wake();
        }
    }

    /**
     * Submits at most one concurrent periodic renewal per active token.
     *
     * @param cycle lifecycle that owns this work
     * @param scan  half the heartbeat interval in nanoseconds
     */
    private synchronized void renew(final Cycle cycle, final long scan) {
        if (current != cycle) {
            return;
        }
        final var now = System.nanoTime();
        active.forEach((claim, execution) -> {
            if (execution.cycle == cycle && now - execution.renewAfter >= 0 && renewing.add(claim.token())) {
                execution.renewAfter = now + 2 * scan;
                cycle.heartbeats.execute(() -> {
                    try {
                        guarded(() -> renew(claim, execution));
                    } finally {
                        renewing.remove(claim.token());
                    }
                });
            }
        });
    }

    /**
     * Renews only the active execution that scheduled this heartbeat and signals confirmed ownership loss.
     *
     * @param claim     attempt identified by its key and ownership token
     * @param execution local state of the admitted attempt
     */
    private void renew(final Claim claim, final Execution execution) {
        if (current == execution.cycle && active.get(claim) == execution && !store.renew(claim)) {
            execution.ownershipLost();
        }
    }

    /**
     * Logs a runtime failure without cancelling future periodic work.
     *
     * @param action maintenance or cleanup operation
     */
    private void guarded(final Runnable action) {
        try {
            action.run();
        } catch (final RuntimeException failure) {
            LOG.error("Scheduler operation failed ({})", failure.getClass().getName());
        }
    }

    // Close admission before other lifecycle phases can start shutting down host resources.

    /**
     * Orders context closure ahead of other lifecycle listeners.
     *
     * @return the highest Spring ordering precedence
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /**
     * Keeps close events on the initiating thread so a handler closing its own context can be recognized.
     *
     * @return false to require synchronous delivery
     */
    @Override
    public boolean supportsAsyncExecution() {
        return false;
    }

    /**
     * Closes admission for this worker's application context. If a handler initiated closure directly,
     * its claim is left to expire because transaction infrastructure may already be unavailable on return.
     *
     * @param event context closure announced by Spring
     */
    @Override
    public synchronized void onApplicationEvent(final ContextClosedEvent event) {
        if (event.getApplicationContext() instanceof ConfigurableApplicationContext context && context.getBeanFactory() == resolver.beans() && current != null) {
            closeAdmission(current);
            // Spring delivers a synchronous close event on the caller. It cannot wait for
            // that same handler to return, nor safely acknowledge it before it returns.
            active.forEach((claim, execution) -> {
                if (execution.runsOn(Thread.currentThread())) {
                    execution.contextClosedByHandler = true;
                    LOG.error("Handler {} closed its own context. Its claim will expire. " + "Use ChronelShutdown.request() to finish before closing", claim.key().name());
                }
            });
        }
    }

    /**
     * Close admission immediately, before a separate thread starts closing the context.
     */
    public synchronized void stopAccepting() {
        if (current != null) {
            closeAdmission(current);
        }
    }

    // Called under the same lock as startClaim. A late acquisition is returned by dispatch.

    /**
     * Stops admitting new attempts and cancels queued handoffs under the admission lock.
     *
     * @param cycle lifecycle that owns this work
     */
    private void closeAdmission(final Cycle cycle) {
        if (cycle.phase == Phase.RUNNING) {
            cycle.phase = Phase.QUIESCING;
            signal.wake();
            active.values().forEach(Execution::cancelPending);
        }
    }

    /**
     * Drains admitted work and completion transactions before terminating heartbeat services.
     * An active handler requesting its own stop delegates the drain to another thread. Concurrent
     * callers synchronize on the same cycle without holding the admission lock while waiting.
     */
    @Override
    public void stop() {
        final Cycle cycle;
        synchronized (this) {
            cycle = current;
            if (cycle == null) {
                return;
            }
            closeAdmission(cycle);
            for (final var execution : active.values()) {
                if (!execution.contextClosedByHandler && execution.runsOn(Thread.currentThread())) {
                    // A handler calling stop() must return before its own claim can be drained.
                    if (cycle.phase != Phase.DRAINING) {
                        cycle.phase = Phase.DRAINING;
                        Thread.ofPlatform().name("chronel-drain").start(this::stop);
                    }
                    return;
                }
            }
            cycle.phase = Phase.DRAINING;
        }
        // Concurrent stops join the same drain. Never hold the admission lock while waiting:
        // the poller may still need it to release a page acquired during shutdown.
        synchronized (cycle) {
            if (cycle != current) {
                return;
            }
            boolean interrupted = false;
            for (final var execution : active.values()) {
                if (execution.contextClosedByHandler) {
                    continue;
                }
                final var handler = execution.thread;
                while (handler.isAlive()) {
                    try {
                        handler.join();
                    } catch (final InterruptedException ex) {
                        interrupted = true;
                    }
                }
            }
            // Keep renewing until the last completion transaction has returned. Stop the
            // producers first so no timer can submit to a closed heartbeat executor.
            interrupted |= drain(cycle.timers);
            interrupted |= drain(cycle.heartbeats);
            current = null;
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ExecutorService.close() would interrupt outstanding database work if the caller were interrupted.

    /**
     * Waits for ongoing database work to finish without interrupting executor threads.
     *
     * @param executor worker-owned executor to terminate
     * @return whether the waiting thread was interrupted and must restore its status
     */
    private static boolean drain(final ExecutorService executor) {
        executor.shutdown();
        boolean interrupted = false;
        while (!executor.isTerminated()) {
            try {
                executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
            } catch (final InterruptedException ex) {
                interrupted = true;
            }
        }
        return interrupted;
    }

    /**
     * Keeps a quiescing cycle visible to Spring so it still receives the stop callback.
     *
     * @return true while running or quiescing, false when stopped or draining
     */
    @Override
    public boolean isRunning() {
        final var cycle = current;
        // Spring must still call stop() after ContextClosedEvent closes admission.
        return cycle != null && cycle.phase != Phase.DRAINING;
    }
}
