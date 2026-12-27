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
     * Enrolls this attempt before it can observe a commit or rollback. Late handlers
     * get a separate batch and do not hold the slots of earlier participants.
     *
     * @param claim successful attempt
     * @return the batch responsible for both acknowledgement and capacity release
     */
    synchronized Batch join(final Claim claim) {
        if (pending == null) {
            pending = new Batch(claim);
        }
        final var batch = pending;
        batch.ready.add(claim);
        remaining.countDown();
        return batch;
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
     * Participants sharing one transaction and one release, even on rollback.
     */
    final class Batch {
        /** First arrival, responsible for committing the batch. */
        private final Claim leader;
        /** Claims appended under the group lock before the leader starts the transaction. */
        private final List<Claim> ready = new ArrayList<>();
        /** Shared result containing only ownership tokens confirmed by the store. */
        private final CompletableFuture<Set<UUID>> committed = new CompletableFuture<>();
        /** Participants that have finished processing the transaction outcome. */
        private int departed;

        /**
         * Assigns responsibility for committing this batch to its first participant.
         *
         * @param leader first successful handler in this batch
         */
        private Batch(final Claim leader) {
            this.leader = leader;
        }

        /**
         * The first participant publishes the transaction result to all other participants.
         *
         * @param store worker transaction boundary
         * @param claim the same claim supplied to {@link CompletionGroup#join}
         * @return whether the transaction confirmed this token
         */
        boolean complete(final TaskStore store, final Claim claim) {
            if (claim == leader) {
                try {
                    awaitHandlers();
                    committed.complete(store.completeBatch(ready));
                } catch (final RuntimeException | Error failure) {
                    committed.completeExceptionally(failure);
                    throw failure;
                }
            }
            return committed.join().contains(claim.token());
        }

        /**
         * The transaction has closed membership before any participant can leave.
         * Count every participant, including expired tokens and failed acknowledgements.
         *
         * @return claims to release together, empty until the last participant leaves
         */
        synchronized List<Claim> leave() {
            return ++departed == ready.size() ? ready : List.of();
        }
    }
}
