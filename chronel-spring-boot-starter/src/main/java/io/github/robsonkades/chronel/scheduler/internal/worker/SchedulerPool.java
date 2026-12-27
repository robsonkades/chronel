package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ConcurrentTaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import io.github.robsonkades.chronel.scheduler.ChronelProperties;
import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.WorkerLimits;
import io.github.robsonkades.chronel.scheduler.internal.metrics.ChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * One destination per distinct scheduler. All its acquisition filters share capacity and backoff.
 */
final class SchedulerPool {
    /**
     * Destination for external execution, absent for direct virtual-thread execution.
     */
    private final @Nullable TaskScheduler scheduler;
    /**
     * Inspectable native pool used to cap reservations at its core size.
     */
    private final @Nullable ScheduledThreadPoolExecutor executor;
    /**
     * Meters shared by all definitions routed here.
     */
    private final ChronelMetrics.Pool metrics;
    /**
     * Admitted attempts retained through completion on a bounded executor.
     */
    private final AtomicInteger inFlight = new AtomicInteger();
    /**
     * Monotonic time in nanoseconds before which a host pool is skipped after a failed handoff.
     */
    private volatile long retryAt = System.nanoTime();

    /**
     * Adapts an executor to Spring scheduling and exposes its capacity when available.
     *
     * @param bean    resolved scheduler or executor, or {@code null} for virtual threads
     * @param metrics instrumentation for this worker
     * @param name    stable scheduler tag
     * @param workers maximum number of simultaneous claims on this instance
     */
    private SchedulerPool(
            final @Nullable Object bean,
            final ChronelMetrics metrics,
            final String name,
            final int workers
    ) {
        scheduler = switch (bean) {
            case null -> null;
            case TaskScheduler spring -> spring;
            case ScheduledExecutorService service -> new ConcurrentTaskScheduler(service);
            default -> throw new ChronelConfigurationException("Unsupported scheduler " + bean);
        };
        final var nativePool = bean instanceof ThreadPoolTaskScheduler spring ? spring.getScheduledExecutor() : bean;
        executor = nativePool instanceof ScheduledThreadPoolExecutor pool ? pool : null;
        this.metrics = metrics.pool(name, executor == null ? () -> workers : executor::getCorePoolSize);
    }

    /**
     * Groups definitions by scheduler identity so aliases share capacity and backoff.
     *
     * @param resolver Spring scheduler lookup
     * @param registry local task definitions and payload codecs
     * @param store    worker transaction boundary
     * @param metrics  instrumentation for this worker
     * @param workers  maximum number of simultaneous claims on this instance
     * @return separately polled selections for limited tasks and the remaining names in each pool
     */
    static List<Selection> prepare(
            final SchedulerResolver resolver,
            final TaskRegistry registry,
            final TaskStore store,
            final ChronelMetrics metrics,
            final int workers
    ) {
        final var pools = new IdentityHashMap<@Nullable Object, SchedulerPool>();
        final var unrestricted = new HashMap<SchedulerPool, Set<String>>();
        final var selections = new ArrayList<Selection>();
        final var beans = new HashMap<String, @Nullable Object>();
        for (final var name : registry.names()) {
            final var route = registry.route(name);
            final var qualifier = route.scheduler();
            if (!beans.containsKey(qualifier)) {
                beans.put(qualifier, resolver.resolve(qualifier));
            }
            final var pool = pools.computeIfAbsent(
                    beans.get(qualifier),
                    bean -> new SchedulerPool(bean, metrics, resolver.nameOf(bean), workers)
            );
            // Several workers may collectively exceed even a limit larger than one worker's budget.
            if (route.slots() != null) {
                selections.add(pool.new Selection(store, Set.of(name), registry, route.slots()));
            } else {
                unrestricted.computeIfAbsent(pool, _ -> new HashSet<>()).add(name);
            }
        }
        unrestricted.forEach((pool, names) -> selections.add(pool.new Selection(store, names, registry, null)));
        return selections;
    }

    /**
     * Exposes the instrumentation selected at startup.
     *
     * @return the pool's shared meters
     */
    ChronelMetrics.Pool metrics() {
        return metrics;
    }

    /**
     * Identifies how the worker should hand off an attempt.
     *
     * @return the host scheduler or {@code null} for direct execution
     */
    @Nullable TaskScheduler scheduler() {
        return scheduler;
    }

    /** Poller-confined timing with a shared counter for committed local work. */
    static final class IdleSelection {
        /** Local commits that can make this selection eligible. */
        private final AtomicLong submissions;
        /** Upper bound on deferral in nanoseconds. */
        private final long maximum;
        /** Last counter value observed before a probe. */
        private long observed;
        /** Current deferral in nanoseconds, zero after a hit. */
        private long delay;
        /** Earliest monotonic time for a remote probe. */
        private long next;

        /**
         * Tracks repeated misses for a single name.
         *
         * @param submissions local commit counter
         * @param maximum polling interval in nanoseconds
         */
        IdleSelection(final AtomicLong submissions, final long maximum) {
            this.submissions = submissions;
            this.maximum = maximum;
        }

        /**
         * Checks for a local commit before applying the delay.
         *
         * @param now monotonic time in nanoseconds
         * @return whether the poller should skip this selection
         */
        boolean deferred(final long now) {
            final var current = submissions.get();
            if (current != observed) {
                observed = current;
                delay = 0;
            }
            return delay != 0 && now - next < 0;
        }

        /**
         * Updates the delay only after an actual acquisition query.
         *
         * @param now monotonic time after the query
         * @param empty whether no claim was granted
         */
        void queried(final long now, final boolean empty) {
            if (empty) {
                delay = delay == 0 ? TimeUnit.MILLISECONDS.toNanos(1) : delay + Math.min(delay, maximum - delay);
                next = now + delay;
            } else {
                delay = 0;
            }
        }
    }

    /**
     * A page contains either one limited task name or only unrestricted names.
     * Each worker has one poller. Task permits are shared across pollers and must
     * be reserved before the acquisition transaction starts.
     */
    final class Selection {
        /**
         * Filter for a subset of the registry, absent when every name belongs here.
         */
        private final @Nullable TaskGateway gateway;
        /**
         * Shared task permits, absent on the unrestricted path.
         */
        private final @Nullable Semaphore slots;
        /** Payload budget shared across selections and workers. */
        private final WorkerLimits limits;
        /** Representative name, used only for single-name limited selections. */
        private final String name;
        /** Poller-local state for an independently queried limited definition. */
        private @Nullable IdleSelection idle;

        /**
         * Prepares the database filter once at worker startup.
         *
         * @param store    worker transaction boundary
         * @param names    task names in this selection
         * @param registry all definitions on this worker
         * @param slots    permits owned by the task definition, or null for unrestricted names
         */
        private Selection(
                final TaskStore store,
                final Set<String> names,
                final TaskRegistry registry,
                final @Nullable Semaphore slots
        ) {
            gateway = names.size() == registry.names().size() ? null : store.prepareSelection(names);
            this.slots = slots;
            limits = registry.limits();
            name = names.iterator().next();
        }

        /**
         * Subscribes only when the selection can skip an independent database request.
         *
         * @param signal local commit notifications
         * @param intervalNanos maximum idle deferral
         */
        void trackSubmissions(final PollSignal signal, final long intervalNanos) {
            if (slots != null && gateway != null) {
                idle = new IdleSelection(signal.watch(name), intervalNanos);
            }
        }

        /** Allows a remote probe after the full idle wait, without erasing previous misses. */
        void rediscover() {
            if (idle != null) {
                idle.next = System.nanoTime();
            }
        }

        /**
         * Identifies the destination used for dispatch and instrumentation.
         *
         * @return the scheduler shared with other selections on the same bean
         */
        SchedulerPool pool() {
            return SchedulerPool.this;
        }

        /**
         * Limits reservations before acquiring any rows.
         *
         * @param store     worker transaction boundary
         * @param worker    identifier of the acquiring worker
         * @param available free worker slots capped at the acquisition batch size
         * @return new attempts, empty when the task or its scheduler is busy
         */
        List<Claim> acquire(final TaskStore store, final UUID worker, final int available) {
            final var now = System.nanoTime();
            if (now - retryAt < 0 || (idle != null && idle.deferred(now))) {
                return List.of();
            }
            int limit = available;
            if (executor != null) {
                if (executor.isShutdown()) {
                    return List.of();
                }
                limit = Math.min(limit, executor.getCorePoolSize() - inFlight.get());
            }
            if (limit <= 0) {
                return List.of();
            }
            if (slots != null) {
                // A racing poller may take some or all of the observed permits. Never wait for them.
                int request;
                do {
                    request = Math.min(limit, slots.availablePermits());
                    if (request == 0) {
                        return List.of();
                    }
                } while (!slots.tryAcquire(request));
                limit = request;
            }
            int retained = 0;
            long chars = 0;
            final int reserved = limits.reserve(limit);
            try {
                if (reserved == 0) {
                    return List.of();
                }
                final var claims = query(store, worker, reserved);
                retained = claims.size();
                if (idle != null) {
                    idle.queried(System.nanoTime(), retained == 0);
                }
                if (limits.payloadBounded()) {
                    for (final var claim : claims) {
                        chars += claim.payload().length();
                    }
                }
                if (executor != null && retained > 0) {
                    inFlight.addAndGet(retained);
                }
                return claims;
            } finally {
                limits.adjust(reserved, chars);
                // Empty pages, partial pages and failed transactions must return unused permits.
                if (slots != null && retained < limit) {
                    slots.release(limit - retained);
                }
            }
        }

        /**
         * Times a single acquisition transaction.
         *
         * @param store  worker transaction boundary
         * @param worker identifier of the acquiring worker
         * @param limit  slots reserved for this page
         * @return the attempts granted by the database
         */
        private List<Claim> query(final TaskStore store, final UUID worker, final int limit) {
            final var start = System.nanoTime();
            try {
                return gateway == null ? store.acquire(worker, limit) : store.acquire(worker, limit, gateway);
            } finally {
                metrics.acquired(System.nanoTime() - start);
            }
        }

        /**
         * Returns the slots for completed or undispatched claims.
         *
         * @param count number of claims whose ownership ended
         */
        void released(final int count) {
            if (executor != null) {
                inFlight.addAndGet(-count);
            }
            if (slots != null) {
                slots.release(count);
            }
        }
    }

    /**
     * Defers the next acquisition by one polling interval.
     *
     * @param properties validated worker settings
     */
    void backoff(final ChronelProperties properties) {
        retryAt = System.nanoTime() + properties.pollInterval().toNanos();
    }
}
