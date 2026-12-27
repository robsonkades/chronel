package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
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
import io.github.robsonkades.chronel.scheduler.internal.WorkerLimits;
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
    private final Map<UUID, Execution> active = new ConcurrentHashMap<>();
    /** Admission and recovery budgets shared by workers of the same registry. */
    private final WorkerLimits limits;
    /** Duration of a confirmed lease in monotonic nanoseconds. */
    private final long leaseNanos;
    /** Half the configured heartbeat interval. */
    private final long scanNanos;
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
        private final ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(
                3,
                Thread.ofPlatform().name("chronel-timer-", 1).factory()
        );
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
        /** Breaks an infrastructure cooldown when admission closes. */
        private final CountDownLatch closing = new CountDownLatch(1);
        /**
         * Index of the next selection to try, advanced after every probe.
         */
        private int cursor;
        /** Tokens waiting for renewal in expiry order, without retaining completed payloads. */
        private final ArrayDeque<UUID> due = new ArrayDeque<>();
        /** Number of drainers submitted or running, guarded by the worker. */
        private int renewing;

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
            timers.setRemoveOnCancelPolicy(true);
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
        /** Attempt associated with the token in the active map. */
        private final Claim claim;
        /** Scheduler-specific timeout instrumentation. */
        private final ChronelMetrics.Pool poolMetrics;
        /** Optional handler budget in nanoseconds, or zero when disabled. */
        private final long timeout;
        /** Whether the initial ownership check admitted this handler. */
        private boolean started;
        /** Terminal loss of authority to acknowledge the handler outcome. */
        private boolean lost;
        /** Whether the execution budget was exhausted, even if interruption was ignored. */
        private boolean timedOut;
        /** Conservative deadline based on the start of the last confirmed database request. */
        private long leaseEnd;
        /** Execution deadline independent of successful renewals. */
        private long timeoutAt;
        /** Single cancellable check for both deadlines, allocated only when needed. */
        private @Nullable ScheduledFuture<?> alarm;
        /** Whether a drainer owns this token, guarded by the worker monitor. */
        private boolean renewing;

        /**
         * Builds the execution before exposing it to the heartbeat and shutdown paths.
         *
         * @param cycle      lifecycle that owns this work
         * @param claim      attempt identified by its key and ownership token
         * @param selection  task group and its scheduler capacity
         * @param group      shared success batch, or {@code null} for individual completion
         * @param renewAfter first lease check deadline in monotonic nanoseconds
         */
        Execution(
                final Cycle cycle,
                final Claim claim,
                final SchedulerPool.Selection selection,
                final @Nullable CompletionGroup group,
                final long renewAfter
        ) {
            this.claim = claim;
            this.poolMetrics = selection.pool().metrics();
            this.timeout = limits.timeoutNanos(claim.key().name());
            this.validateAfter = renewAfter;
            this.leaseEnd = renewAfter - scanNanos + leaseNanos;
            this.renewAfter = renewAfter;
            this.cycle = cycle;
            final var pool = selection.pool();
            scheduled = pool.scheduler() == null ? null : new ScheduledInvocation(
                    registry,
                    claim,
                    pool.metrics(),
                    this::mayStart
            );
            thread = taskThreads.newThread(() -> run(this, claim, group, selection));
        }

        // Include acquisition, dispatch and any time spent queued in the host scheduler.
        // A periodic heartbeat may move renewAfter, but must never move this first-start check.

        /**
         * Rechecks ownership after a slow grant or handoff and rejects a renewal that took a full lease.
         *
         * @return whether the handler may start in the current lifecycle
         */
        boolean mayStart() {
            if (cycle.phase != Phase.RUNNING) {
                return false;
            }
            if (System.nanoTime() - validateAfter >= 0) {
                try {
                    if (!limits.renewals().tryAcquire(scanNanos, TimeUnit.NANOSECONDS)) {
                        return false;
                    }
                    try {
                        final var before = System.nanoTime();
                        if (cycle.phase != Phase.RUNNING || !store.renew(claim)) {
                            return false;
                        }
                        leaseEnd = before + leaseNanos;
                    } finally {
                        limits.renewals().release();
                    }
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                } catch (final RuntimeException failure) {
                    LOG.error("Could not verify the lease before starting {} ({})",
                            claim.key().name(), failure.getClass().getName());
                    return false;
                }
            }
            synchronized (this) {
                final var now = System.nanoTime();
                if (cycle.phase != Phase.RUNNING || now - leaseEnd >= 0) {
                    return false;
                }
                started = true;
                if (timeout > 0) {
                    timeoutAt = now + timeout;
                    arm(Math.min(timeout, leaseEnd - now));
                }
                return true;
            }
        }

        /**
         * Schedules a deadline check independently of JDBC renewal progress.
         *
         * @param delay remaining monotonic nanoseconds
         */
        private void arm(final long delay) {
            alarm = cycle.timers.schedule(this::checkDeadline, delay, TimeUnit.NANOSECONDS);
        }

        /** Interrupts once per deadline and follows successful lease extensions without polling JDBC. */
        private void checkDeadline() {
            synchronized (this) {
                if (!handling || lost) {
                    return;
                }
                final var now = System.nanoTime();
                if (now - leaseEnd >= 0) {
                    ownershipLost();
                    return;
                }
                if (timeout == 0 || timedOut) {
                    arm(leaseEnd - now);
                    return;
                }
                if (now - timeoutAt < 0) {
                    arm(Math.min(leaseEnd - now, timeoutAt - now));
                    return;
                }
                timedOut = true;
                thread.interrupt();
                arm(leaseEnd - now);
            }
            reportTimeout();
        }

        /** Reports the first timeout without exposing the payload or ownership token. */
        private void reportTimeout() {
            LOG.warn("Execution timeout for {}", claim.key().name());
            poolMetrics.timedOut(claim.key().name());
        }

        /**
         * Arms a watchdog when handler execution lasts until the first periodic renewal.
         *
         * @param now monotonic time at scan start
         * @return whether to include the token in this scan
         */
        synchronized boolean due(final long now) {
            if (!started || lost || now - renewAfter < 0) {
                return false;
            }
            if (handling && alarm == null) {
                arm(Math.max(0, leaseEnd - System.nanoTime()));
            }
            return true;
        }

        /**
         * Reads the priority used by the scanner.
         *
         * @return current local lease deadline
         */
        synchronized long deadline() {
            return leaseEnd;
        }

        /**
         * Checks ownership again after waiting for a renewal slot.
         *
         * @param now monotonic time before the request
         * @return whether the caller may contact the store
         */
        synchronized boolean canRenew(final long now) {
            if (handling && now - leaseEnd >= 0) {
                ownershipLost();
            }
            if (lost) {
                return false;
            }
            renewAfter = now + 2 * scanNanos;
            return true;
        }

        /**
         * Extends a live deadline only after the renewal transaction returns successfully.
         *
         * @param before monotonic time before the database request
         * @param confirmed whether the store accepted the token
         */
        synchronized void renewed(final long before, final boolean confirmed) {
            if (!confirmed || System.nanoTime() - leaseEnd >= 0) {
                ownershipLost();
            } else if (!lost) {
                // A slow response must never add network time to the confirmed lease.
                leaseEnd = before + leaseNanos;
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
         *
         * @param outcome result observed by the invocation thread
         * @return the outcome after accounting for any execution timeout
         */
        Attempt handlerFinished(final Attempt outcome) {
            final boolean missedAlarm;
            synchronized (this) {
                handling = false;
                if (alarm != null) {
                    alarm.cancel(false);
                }
                final var now = System.nanoTime();
                if (started && now - leaseEnd >= 0) {
                    lost = true;
                }
                missedAlarm = started && !timedOut && timeout > 0 && now - timeoutAt >= 0;
                timedOut |= missedAlarm;
            }
            if (missedAlarm) {
                reportTimeout();
            }
            if (timedOut) {
                // The cancellation concerns handler work, not the failure acknowledgement.
                Thread.interrupted();
                return Attempt.FAILED;
            }
            return outcome;
        }

        // Renewals continue through completion. A renewal can see our own commit release the
        // token while the driver is still cleaning up the connection on this thread.

        /**
         * Interrupts an active handler or its handoff coordinator when the lease is lost.
         */
        synchronized void ownershipLost() {
            if (handling && !lost) {
                lost = true;
                thread.interrupt();
                LOG.warn("Lost ownership while executing {}", claim.key().name());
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
        this.limits = registry.limits();
        this.leaseNanos = TimeUnit.NANOSECONDS.convert(properties.leaseDuration());
        this.scanNanos = TimeUnit.NANOSECONDS.convert(properties.heartbeatInterval()) / 2;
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
        for (final var selection : selections) {
            selection.trackSubmissions(signal, TimeUnit.NANOSECONDS.convert(properties.pollInterval()));
        }
        final var batchCompletions = store.prepareWorker();
        new RecurringTaskRegistrar(store, registry).registerAll();
        final var cycle = new Cycle(batchCompletions, selections);
        current = cycle;
        try {
            final var delay = TimeUnit.NANOSECONDS.convert(properties.startupDelay());
            final var heartbeat = TimeUnit.NANOSECONDS.convert(properties.heartbeatInterval());
            // Scan twice per interval so even a claim admitted immediately after a scan
            // gets its first renewal by one heartbeat. Short jobs never need a renewal.
            cycle.timers.scheduleWithFixedDelay(
                    () -> guarded(() -> renew(cycle)),
                    Math.addExact(delay, scanNanos),
                    scanNanos,
                    TimeUnit.NANOSECONDS
            );
            cycle.timers.scheduleWithFixedDelay(
                    () -> guarded(() -> recover(cycle)),
                    Math.addExact(delay, ThreadLocalRandom.current().nextLong(Math.min(scanNanos, 1_000_000_000L))),
                    heartbeat,
                    TimeUnit.NANOSECONDS
            );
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
        // Each call crosses the transactional proxy. A failure only rolls back its own page.
        while (cycle.phase == Phase.RUNNING) {
            final var count = store.recover();
            if (count > 0) {
                signal.wake();
                metrics.recovered(count);
            }
            if (count < limits.recoveryBatchSize()) {
                return;
            }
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
        final var initial = Math.min(interval, 1_000);
        long backoff = initial;
        while (cycle.phase == Phase.RUNNING) {
            try {
                final var available = availableSlots();
                final var dispatched = available > 0 && dispatchNext(cycle, available);
                backoff = initial;
                if (dispatched) {
                    continue;
                }
                if (cycle.phase == Phase.RUNNING) {
                    final var jitter = ThreadLocalRandom.current().nextLong(1 + interval / 10);
                    if (!signal.await(interval - jitter)) {
                        cycle.selections.forEach(SchedulerPool.Selection::rediscover);
                    }
                }
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (final RuntimeException failure) {
                LOG.error("Could not poll for tasks ({})", failure.getClass().getName());
                try {
                    // Submissions cannot shorten an infrastructure cooldown. Shutdown can.
                    final var wait = ThreadLocalRandom.current().nextLong(Math.max(1, backoff / 2), backoff + 1);
                    cycle.closing.await(wait, TimeUnit.MILLISECONDS);
                    backoff = Math.min(30_000, backoff * 2);
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * Reads capacity under the same lock as batch removal. A submission or poll
     * timeout may wake the poller while a batch is being released.
     *
     * @return slots available to the next acquisition
     */
    private synchronized int availableSlots() {
        return properties.workers() - active.size();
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
            final var renewAfter = System.nanoTime() + scanNanos;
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
    private void dispatch(
            final Cycle cycle,
            final SchedulerPool.Selection selection,
            final List<Claim> claims,
            final long renewAfter
    ) {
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
                        limits.release(unstarted);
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
        if (active.putIfAbsent(claim.token(), execution) != null) {
            throw new IllegalStateException("Duplicate active claim token");
        }
        try {
            execution.thread.start();
            return true;
        } catch (final RuntimeException | Error failure) {
            active.remove(claim.token(), execution);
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
                if (!execution.mayStart()) {
                    return Attempt.NOT_STARTED;
                }
                pool.metrics().execute(registry, claim);
                return Attempt.SUCCEEDED;
            }
            final var invocation = Objects.requireNonNull(execution.scheduled);
            return invocation.invoke(
                    scheduler,
                    properties.heartbeatInterval()
            ) ? Attempt.SUCCEEDED : Attempt.NOT_STARTED;
        } catch (final Exception failure) {
            final var cause = failure instanceof CompletionException ? failure.getCause() : null;
            LOG.warn(
                    "Handler failed for {} ({})",
                    claim.key().name(),
                    (cause == null ? failure : cause).getClass().getName()
            );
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
    private void run(
            final Execution execution,
            final Claim claim,
            final @Nullable CompletionGroup group,
            final SchedulerPool.Selection selection
    ) {
        CompletionGroup.@Nullable Batch batch = null;
        try {
            final var attempt = execution.handlerFinished(invoke(execution, claim, selection.pool()));
            if (execution.lost) {
                // A later heartbeat response cannot restore authority to a cancelled attempt.
                return;
            }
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
            final boolean committed;
            if (succeeded && group != null && registry.allowsBatch(claim.key().name())) {
                batch = group.join(claim);
                committed = batch.complete(store, claim);
            } else {
                committed = store.complete(claim, succeeded);
            }
            if (!committed) {
                LOG.warn("Lost ownership before completing {}", claim.key().name());
            }
        } catch (final RuntimeException failure) {
            LOG.error("Could not confirm completion for {} ({})", claim.key().name(), failure.getClass().getName());
        } finally {
            if (batch == null) {
                limits.release(claim);
                selection.released(1);
                active.remove(claim.token(), execution);
                signal.wake();
            } else {
                final var finished = batch.leave();
                if (!finished.isEmpty()) {
                    releaseBatch(selection, finished);
                }
            }
        }
    }

    /**
     * Publishes all slots from one completed transaction in a single poller wake-up.
     * All participants came from the same selection and have exited handler code.
     *
     * @param selection owner of the scheduler and concurrency permits
     * @param finished all attempts in this transaction, regardless of its outcome
     */
    private synchronized void releaseBatch(final SchedulerPool.Selection selection, final List<Claim> finished) {
        long chars = 0;
        for (final var claim : finished) {
            active.remove(claim.token());
            if (limits.payloadBounded()) {
                chars += claim.payload().length();
            }
        }
        limits.adjust(0, -chars);
        selection.released(finished.size());
        signal.wake();
    }

    /**
     * Prioritizes the earliest deadlines and bounds the number of renewal tasks.
     *
     * @param cycle lifecycle that owns the current scan
     */
    private synchronized void renew(final Cycle cycle) {
        if (current != cycle) {
            return;
        }
        final var now = System.nanoTime();
        final var due = new ArrayList<Execution>();
        for (final var execution : active.values()) {
            if (execution.cycle == cycle && !execution.renewing && execution.due(now)) {
                due.add(execution);
            }
        }
        due.sort(Comparator.comparingLong(execution -> execution.deadline() - now));
        cycle.due.clear();
        for (final var execution : due) {
            cycle.due.add(execution.claim.token());
        }
        final var count = Math.min(cycle.due.size(), limits.renewalConcurrency() - cycle.renewing);
        for (int i = 0; i < count; i++) {
            cycle.heartbeats.execute(() -> drainRenewals(cycle));
            cycle.renewing++;
        }
    }

    /**
     * Drains eligible tokens using one of the bounded renewal tasks.
     *
     * @param cycle lifecycle that selected these tokens
     */
    private void drainRenewals(final Cycle cycle) {
        try {
            while (true) {
                final Execution execution;
                synchronized (this) {
                    final var token = cycle.due.poll();
                    if (token == null) {
                        return;
                    }
                    execution = active.get(token);
                    if (execution == null || execution.cycle != cycle) {
                        continue;
                    }
                    execution.renewing = true;
                }
                try {
                    renewOne(execution);
                } finally {
                    synchronized (this) {
                        execution.renewing = false;
                    }
                }
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                cycle.renewing--;
            }
        }
    }

    /**
     * Rechecks identity and authority after obtaining a shared JDBC permit.
     *
     * @param execution attempt selected by the scanner
     * @throws InterruptedException if interrupted during admission
     */
    private void renewOne(final Execution execution) throws InterruptedException {
        final var claim = execution.claim;
        // Do not let another worker's stalled checkout hold this worker open after physical exit.
        while (active.get(claim.token()) == execution) {
            if (!limits.renewals().tryAcquire(100, TimeUnit.MILLISECONDS)) {
                continue;
            }
            try {
                final var before = System.nanoTime();
                if (active.get(claim.token()) == execution && execution.canRenew(before)) {
                    guarded(() -> execution.renewed(before, store.renew(claim)));
                }
                return;
            } finally {
                limits.renewals().release();
            }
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
            active.values().forEach(execution -> {
                if (execution.runsOn(Thread.currentThread())) {
                    execution.contextClosedByHandler = true;
                    LOG.error(
                            "Handler {} closed its own context. Its claim will expire. " + "Use ChronelShutdown.request() to finish before closing",
                            execution.claim.key().name()
                    );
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
            cycle.closing.countDown();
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
