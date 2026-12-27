package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Coalesces local wake-ups into one pending notification that survives a concurrent scan.
 */
public final class PollSignal {
    /**
     * Single-slot queue that prevents an unbounded backlog of redundant scans.
     */
    private final ArrayBlockingQueue<Boolean> pending = new ArrayBlockingQueue<>(1);
    /** Commit counters allocated only for local definitions with a dedicated selection. */
    private final ConcurrentHashMap<String, AtomicLong> submissions = new ConcurrentHashMap<>();

    /**
     * Observes commits for a limited task independently of capacity notifications.
     *
     * @param name registered task name
     * @return shared submission and resume counter
     */
    AtomicLong watch(final String name) {
        return submissions.computeIfAbsent(name, _ -> new AtomicLong());
    }

    /**
     * Creates a signal with no outstanding wake-up.
     */
    public PollSignal() {
    }

    /**
     * Registers a wake-up that is discarded on rollback.
     *
     * @param name local task name whose selection should be probed again
     * @throws IllegalStateException if transaction synchronization is inactive
     */
    public void afterCommit(final String name) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                final var counter = submissions.get(name);
                if (counter != null) {
                    counter.incrementAndGet();
                }
                wake();
            }
        });
    }

    /**
     * Requests an immediate scan without blocking if one is already pending.
     */
    void wake() {
        pending.offer(true);
    }

    /**
     * Consumes a pending notification or returns after the idle wait.
     *
     * @param millis maximum wait in milliseconds
     * @return true when woken by a notification
     * @throws InterruptedException if interrupted while waiting
     */
    boolean await(final long millis) throws InterruptedException {
        return pending.poll(millis, TimeUnit.MILLISECONDS) != null;
    }
}
