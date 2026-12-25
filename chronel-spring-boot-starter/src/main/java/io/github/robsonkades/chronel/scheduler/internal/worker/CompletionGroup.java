package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.Nullable;

import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;

/**
 * Coalesce successes from one acquisition without waiting indefinitely for a slow handler.
 */
final class CompletionGroup {
    /**
     * Number of acquired attempts that have yet to report success, including any that failed.
     */
    private final CountDownLatch remaining;
    /**
     * Batch accepting successful handlers until its leader detaches it.
     */
    private @Nullable Batch pending;

    /**
     * Opens a collection window for a single page of acquired work.
     *
     * @param size number of attempts in the page
     */
    CompletionGroup(final int size) {
        remaining = new CountDownLatch(size);
    }

    /**
     * Joins a success batch. Its first participant performs the commit and shares its outcome.
     *
     * @param store worker transaction boundary
     * @param claim attempt identified by its key and ownership token
     * @return whether the transaction confirmed this attempt's token
     */
    boolean complete(final TaskStore store, final Claim claim) {
        final Batch batch;
        final boolean leader;
        synchronized (this) {
            if (pending == null) {
                pending = new Batch();
            }
            batch = pending;
            leader = batch.ready.isEmpty();
            batch.ready.add(claim);
            remaining.countDown();
        }
        if (leader) {
            commit(store, batch);
        }
        return batch.committed.join().contains(claim.token());
    }

    /**
     * Waits up to two milliseconds for peers and detaches a partial batch on timeout or interruption.
     */
    private void awaitHandlers() {
        try {
            if (remaining.await(2, TimeUnit.MILLISECONDS)) {
                // All writers added their claim before counting down. No late arrivals remain.
                return;
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            // Detach the partial batch before any late handler can join it during commit.
            pending = null;
        }
    }

    /**
     * Publishes confirmed tokens or propagates the transaction failure to all participants.
     *
     * @param store worker transaction boundary
     * @param batch successes collected by this leader
     */
    private void commit(final TaskStore store, final Batch batch) {
        try {
            awaitHandlers();
            batch.committed.complete(store.completeBatch(batch.ready));
        } catch (final RuntimeException | Error failure) {
            batch.committed.completeExceptionally(failure);
            throw failure;
        }
    }

    /**
     * A set of successful claims awaiting the same database commit.
     */
    private static final class Batch {
        /**
         * Claims appended before decrementing the group latch.
         */
        private final List<Claim> ready = new ArrayList<>();
        /**
         * Shared result containing only ownership tokens confirmed by the store.
         */
        private final CompletableFuture<Set<UUID>> committed = new CompletableFuture<>();

        /**
         * Opens an empty batch whose first participant will coordinate the commit.
         */
        private Batch() {
        }
    }
}
