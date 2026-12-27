package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.Claim;

/**
 * Persistence operations scoped to one task registry. The caller owns the transaction.
 */
public interface TaskGateway {
    /**
     * Reads the scheduling clock. Embedded H2 uses the shared host clock to avoid transaction-frozen timestamps.
     *
     * @return the instant used for eligibility and lease checks
     */
    Instant now();

    /**
     * Counts queue states in one aggregate query.
     *
     * @return the latest table-wide snapshot
     */
    QueueCounts queueCounts();

    /**
     * Inserts an unclaimed instance without a stored schedule, including static recurring definitions.
     *
     * @param key      definition name and instance ID
     * @param payload  JSON stored for this instance
     * @param when     earliest execution time
     * @param priority tie-breaker for equal due times, higher values first
     */
    default void insert(final TaskKey key, final String payload, final Instant when, final int priority) {
        insert(key, payload, when, priority, null);
    }

    /**
     * Persists a new instance with matching nominal and eligible times. Existing keys are never overwritten.
     *
     * @param key        definition name and instance ID
     * @param payload    JSON stored for this instance
     * @param when       earliest execution time
     * @param priority   tie-breaker for equal due times, higher values first
     * @param recurrence encoded payload schedule, or {@code null} when absent
     * @throws org.springframework.dao.DataIntegrityViolationException if the key violates a uniqueness constraint
     */
    void insert(
            final TaskKey key,
            final String payload,
            final Instant when,
            final int priority,
            final @Nullable String recurrence
    );

    /**
     * Sets the pause flag without cancelling an active attempt.
     *
     * @param key definition name and instance ID
     * @return whether the row exists
     */
    boolean pause(final TaskKey key);

    /**
     * Clears the pause flag and resets an exhausted attempt budget when unpausing.
     *
     * @param key         definition name and instance ID
     * @param maxAttempts threshold for resetting prior failures
     * @return whether the row exists
     */
    boolean resume(final TaskKey key, final int maxAttempts);

    /**
     * Tests for a stored key independently of its execution state.
     *
     * @param key definition name and instance ID
     * @return whether the instance exists
     */
    boolean exists(final TaskKey key);

    /**
     * Looks up static schedules by the reserved instance ID {@code recurring}.
     *
     * @param names task names visible to this selection
     * @return names already materialized in the queue
     */
    Set<String> registered(final List<String> names);

    /**
     * Publish any membership required before the first poll.
     */
    default void prepareWorker() {
    }

    /**
     * Creates a selection for the handlers routed to one scheduler.
     *
     * @param names task names visible to this selection
     * @return a gateway retaining the same data source and dialect
     */
    TaskGateway forNames(final Set<String> names);

    /**
     * Locks eligible rows and grants ownership in the caller's transaction.
     *
     * @param worker identifier of the acquiring worker
     * @param limit  maximum number of rows to select
     * @return new attempts with a distinct token for every row
     */
    List<Claim> acquire(final UUID worker, final int limit);

    /**
     * Finds possible expirations to recheck under a row lock.
     *
     * @param cutoff inclusive expiry threshold
     * @param limit  maximum number of rows to select
     * @return keys with stale heartbeats among the selected definitions
     */
    List<TaskKey> expired(final Instant cutoff, final int limit);

    /**
     * Locks an instance for a state transition.
     *
     * @param key definition name and instance ID
     * @return current row state or {@code null} if the instance disappeared
     */
    @Nullable LockedTask lock(final TaskKey key);

    /**
     * Locks an instance only if the original attempt token still matches. The caller checks lease freshness
     * separately.
     *
     * @param claim attempt identified by its key and ownership token
     * @return the matching state or {@code null} if ownership changed
     */
    @Nullable LockedTask lock(final Claim claim);

    /**
     * Refreshes a live lease without changing the pause flag.
     *
     * @param task state read under the row lock
     * @param now  current database time
     */
    void renew(final LockedTask task, final Instant now);

    /**
     * Returns unstarted work without consuming a retry or changing its due time.
     *
     * @param task state read under the row lock
     */
    void release(final LockedTask task);

    /**
     * Removes the successfully completed one-time instance.
     *
     * @param task state read under the row lock
     */
    void remove(final LockedTask task);

    /**
     * Records a failure and releases the row while preserving its nominal scheduled time.
     *
     * @param task state read under the row lock
     * @param now  current database time
     * @param next earliest time to retry this occurrence
     */
    void retry(final LockedTask task, final Instant now, final Instant next);

    /**
     * Pauses a failed instance for intervention and clears its ownership.
     *
     * @param task state read under the row lock
     * @param now  current database time
     */
    void exhaust(final LockedTask task, final Instant now);

    /**
     * Releases the current occurrence and resets the failure count for the next one.
     *
     * @param task    state read under the row lock
     * @param now     current database time
     * @param next    next nominal and eligible time
     * @param success whether to record a success instead of an exhausted failure
     */
    void advance(final LockedTask task, final Instant now, final Instant next, final boolean success);

    /**
     * Reports the grouped completion capability of the configured layout.
     *
     * @return batch operations or an empty optional for individual writes
     */
    default Optional<Batch> batch() {
        return Optional.empty();
    }

    /**
     * Optional set operations for successful handlers in the same transaction.
     */
    interface Batch {
        /**
         * Locks rows that still match their claim tokens before checking any heartbeat cutoff.
         *
         * @param claims attempts from one acquisition
         * @return matching claims with the state needed to calculate the next occurrence
         */
        List<Locked> lockAll(final List<Claim> claims);

        /**
         * Advances successful recurring claims in the transaction that locked them.
         *
         * @param rows live attempts with their next due times
         * @param now  current database time
         */
        void rearm(final List<Rearm> rows, final Instant now);

        /**
         * Removes successful one-time claims after verifying ownership under lock.
         *
         * @param claims attempts from one acquisition
         */
        void delete(final List<Claim> claims);

        /**
         * Represents a matching token locked for grouped completion.
         *
         * @param claim      attempt identified by its key and ownership token
         * @param scheduled  nominal due time of the occurrence
         * @param heartbeat  database time marking the last known ownership
         * @param recurrence encoded payload schedule, or {@code null} when absent
         */
        record Locked(Claim claim, Instant scheduled, Instant heartbeat, @Nullable String recurrence) {
        }

        /**
         * Pairs a successful claim with its next occurrence.
         *
         * @param claim attempt identified by its key and ownership token
         * @param due   new nominal and eligible time
         */
        record Rearm(Claim claim, Instant due) {
        }
    }

    /**
     * Captures table-wide counts without restricting results to local definitions.
     *
     * @param pending unpaused, unclaimed rows including future work
     * @param overdue pending rows whose eligible time has arrived
     * @param paused  rows with the pause flag set
     */
    record QueueCounts(long pending, long overdue, long paused) {
    }
}
