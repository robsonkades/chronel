package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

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

    /**
     * Creates a signal with no outstanding wake-up.
     */
    public PollSignal() {
    }

    /**
     * Registers a wake-up that is discarded on rollback.
     *
     * @throws IllegalStateException if transaction synchronization is inactive
     */
    public void afterCommit() {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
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
     * @throws InterruptedException if interrupted while waiting
     */
    void await(final long millis) throws InterruptedException {
        pending.poll(millis, TimeUnit.MILLISECONDS);
    }
}
