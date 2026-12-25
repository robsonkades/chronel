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
import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ConcurrentTaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import io.github.robsonkades.chronel.scheduler.ChronelProperties;
import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.metrics.ChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * One acquisition filter per distinct scheduler. Aliases and the default share capacity.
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
     * Narrowed gateway when multiple scheduler groups share the worker.
     */
    private final @Nullable TaskGateway selection;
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
     * @param bean      resolved scheduler or executor, or {@code null} for virtual threads
     * @param selection pool-specific filter, or {@code null} to use the whole registry
     * @param metrics   instrumentation for this worker
     * @param name      stable scheduler tag
     * @param workers   maximum number of simultaneous claims on this instance
     */
    private SchedulerPool(final @Nullable Object bean, final @Nullable TaskGateway selection, final ChronelMetrics metrics, final String name, final int workers) {
        this.selection = selection;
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
     * Groups definitions by scheduler identity so aliases share capacity and membership.
     *
     * @param resolver Spring scheduler lookup
     * @param registry local task definitions and payload codecs
     * @param store    worker transaction boundary
     * @param metrics  instrumentation for this worker
     * @param workers  maximum number of simultaneous claims on this instance
     * @return one acquisition pool per distinct destination
     */
    static List<SchedulerPool> prepare(final SchedulerResolver resolver, final TaskRegistry registry, final TaskStore store, final ChronelMetrics metrics, final int workers) {
        final var groups = new IdentityHashMap<@Nullable Object, Set<String>>();
        final var beans = new HashMap<String, @Nullable Object>();
        for (final var name : registry.names()) {
            final var qualifier = registry.scheduler(name);
            if (!beans.containsKey(qualifier)) {
                beans.put(qualifier, resolver.resolve(qualifier));
            }
            groups.computeIfAbsent(beans.get(qualifier), _ -> new HashSet<>()).add(name);
        }
        final var pools = new ArrayList<SchedulerPool>();
        groups.forEach((bean, names) -> {
            final var selection = groups.size() > 1 ? store.prepareSelection(names) : null;
            pools.add(new SchedulerPool(bean, selection, metrics, resolver.nameOf(bean), workers));
        });
        return pools;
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

    /**
     * Limits reservations to the remaining worker and executor capacity, respecting handoff backoff.
     *
     * @param store     worker transaction boundary
     * @param worker    identifier of the acquiring worker
     * @param available free worker slots
     * @return new attempts, possibly empty when the pool is busy or unavailable
     */
    List<Claim> acquire(final TaskStore store, final UUID worker, final int available) {
        if (scheduler != null && System.nanoTime() - retryAt < 0) {
            return List.of();
        }
        final int limit;
        if (executor == null) {
            limit = available;
        } else {
            limit = Math.min(available, executor.getCorePoolSize() - inFlight.get());
            if (limit <= 0 || executor.isShutdown()) {
                return List.of();
            }
        }
        final var start = System.nanoTime();
        try {
            return selection == null ? store.acquire(worker, limit) : store.acquire(worker, limit, selection);
        } finally {
            metrics.acquired(System.nanoTime() - start);
        }
    }

    /**
     * Reserves one slot when native executor capacity is known.
     */
    void admitted() {
        if (executor != null) {
            inFlight.incrementAndGet();
        }
    }

    /**
     * Returns one bounded slot after completion or failed thread startup.
     */
    void released() {
        if (executor != null) {
            inFlight.decrementAndGet();
        }
    }

    /**
     * Defers the next host handoff by one polling interval.
     *
     * @param properties validated worker settings
     */
    void backoff(final ChronelProperties properties) {
        retryAt = System.nanoTime() + properties.pollInterval().toNanos();
    }
}
