package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.ConcurrentLruCache;

import io.github.robsonkades.chronel.scheduler.ChronelProperties;
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.Task;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;
import io.github.robsonkades.chronel.scheduler.exception.ScheduleExecutionException;
import io.github.robsonkades.chronel.scheduler.exception.TaskPersistenceException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.Schedules;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway.Batch;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * Transaction boundary for the worker. Each operation commits before control returns
 * to the caller. Handlers execute between acquisition and completion transactions.
 * A claim token and a live lease are required to confirm an attempt.
 */
@Transactional(propagation = Propagation.REQUIRES_NEW)
public class TaskStore {
    /**
     * Reports unusable recurring schedules found during lease recovery.
     */
    private static final Logger LOG = LoggerFactory.getLogger(TaskStore.class);
    /**
     * Performs row locks and writes inside each store transaction.
     */
    private final TaskGateway gateway;
    /**
     * Resolves the runtime definition associated with a locked key.
     */
    private final TaskRegistry registry;
    /**
     * Supplies acquisition limits, lease length and retry policy.
     */
    private final ChronelProperties properties;
    /**
     * Caches at most 1,024 decoded rules, keyed by their complete persisted text.
     */
    private final ConcurrentLruCache<String, Schedule> schedules = new ConcurrentLruCache<>(1024, Schedules::decode);

    /**
     * Associates worker state transitions with the local registry and database gateway.
     *
     * @param gateway    queue operations bound to the application's data source
     * @param registry   local task definitions and payload codecs
     * @param properties validated worker settings
     */
    public TaskStore(final TaskGateway gateway, final TaskRegistry registry, final ChronelProperties properties) {
        this.gateway = gateway;
        this.registry = registry;
        this.properties = properties;
    }

    /**
     * Publishes registry membership and intersects the completion setting with dialect support.
     *
     * @return whether successful handlers can share completion transactions
     */
    public boolean prepareWorker() {
        gateway.prepareWorker();
        return properties.batchCompletions() && gateway.batch().isPresent();
    }

    /**
     * Initializes the membership used by a single scheduler group.
     *
     * @param names task names visible to this selection
     * @return a gateway ready to acquire from this subset
     */
    public TaskGateway prepareSelection(final Set<String> names) {
        final var selection = gateway.forNames(names);
        selection.prepareWorker();
        return selection;
    }

    /**
     * Creates a missing static recurrence using database time for the initial calculation. Existing schedules
     * retain their stored state.
     *
     * @param task registered payload-free definition
     * @throws InvalidScheduleException if its first due time does not advance
     */
    public void register(final Task.Recurring task) {
        final var key = new TaskKey(task.name(), "recurring");
        if (!exists(key)) {
            final var now = gateway.now();
            final var first = task.schedule().next(now, now);
            if (!first.isAfter(now)) {
                throw new InvalidScheduleException("Schedule did not advance for " + task.name());
            }
            gateway.insert(key, "null", first, 0);
        }
    }

    /**
     * Checks which named static schedules have already been persisted.
     *
     * @param names task names visible to this selection
     * @return the subset with a stored recurring instance
     */
    public Set<String> registered(final List<String> names) {
        return gateway.registered(names);
    }

    /**
     * Confirms successful attempts from one acquisition in a shared transaction.
     * Ownership is checked again after all matching rows have been locked.
     *
     * @param claims attempts whose handlers completed successfully
     * @return tokens confirmed by this transaction, excluding lost, expired or invalid recurrences
     * @throws TaskPersistenceException if the gateway does not support batch completion
     */
    public Set<UUID> completeBatch(final List<Claim> claims) {
        final var batch = gateway
                .batch()
                .orElseThrow(() -> new TaskPersistenceException("Batch completion unavailable"));
        final var locked = batch.lockAll(claims);
        if (locked.isEmpty()) {
            return Set.of();
        }
        // Waiting for any lock can outlive the lease. Take one timestamp after the final lock.
        final var now = gateway.now();
        final var cutoff = now.minus(properties.leaseDuration());
        final var rearm = new ArrayList<Batch.Rearm>();
        final var delete = new ArrayList<Claim>();
        final var completed = new HashSet<UUID>();
        for (final var row : locked) {
            if (!row.heartbeat().isAfter(cutoff)) {
                continue;
            }
            final var claim = row.claim();
            try {
                final var schedule = schedule(claim.key(), row.recurrence());
                if (schedule != null) {
                    rearm.add(new Batch.Rearm(claim, nextTime(claim.key(), schedule, row.scheduled(), now)));
                } else {
                    delete.add(claim);
                }
            } catch (final InvalidScheduleException | ScheduleExecutionException | DateTimeException
                           | ArithmeticException invalid) {
                // Leave just this claim to expire. Recovery owns attempt accounting and exhaustion.
                LOG.error("Cannot advance {}, leaving for recovery ({})",
                        claim.key().name(), invalid.getClass().getName());
                continue;
            }
            completed.add(claim.token());
        }
        batch.rearm(rearm, now);
        batch.delete(delete);
        return completed;
    }

    /**
     * Checks for a key, including paused and already claimed instances.
     *
     * @param key definition name and instance ID
     * @return whether the row is present
     */
    public boolean exists(final TaskKey key) {
        return gateway.exists(key);
    }

    /**
     * Requests at most one eligible attempt across the local registry.
     *
     * @param worker identifier of the acquiring worker
     * @return a claim or an empty optional when no work was granted
     */
    public Optional<Claim> acquire(final UUID worker) {
        return acquire(worker, 1).stream().findFirst();
    }

    /**
     * Acquires from all local definitions up to the remaining worker budget.
     *
     * @param worker    identifier of the acquiring worker
     * @param available free worker slots
     * @return attempts granted in this transaction
     */
    public List<Claim> acquire(final UUID worker, final int available) {
        return acquire(worker, available, gateway);
    }

    /**
     * Caps the request by free slots, configured workers and batch size before calling the selected dialect.
     *
     * @param worker    identifier of the acquiring worker
     * @param available free worker slots
     * @param selection gateway scoped to the destination pool
     * @return a page of attempts, empty when no capacity or eligible work is available
     */
    public List<Claim> acquire(final UUID worker, final int available, final TaskGateway selection) {
        if (registry.names().isEmpty() || available <= 0) {
            return List.of();
        }
        final var limit = Math.min(available, Math.min(properties.batchSize(), properties.workers()));
        return selection.acquire(worker, limit);
    }

    /**
     * Returns a live claim to the queue without charging an attempt.
     * The caller must first ensure that the handler can no longer start.
     *
     * @param claim acquisition cancelled before execution
     */
    public void releaseUnstarted(final Claim claim) {
        final var task = gateway.lock(claim);
        if (task != null && task.live(gateway.now().minus(properties.leaseDuration()))) {
            gateway.release(task);
        }
    }

    /**
     * Locks by token and checks the lease against a fresh clock reading before extending it.
     *
     * @param claim attempt identified by its key and ownership token
     * @return false when ownership was lost or the heartbeat expired
     */
    public boolean renew(final Claim claim) {
        final var task = gateway.lock(claim);
        final var now = gateway.now();
        if (task == null || !task.live(now.minus(properties.leaseDuration()))) {
            return false;
        }
        gateway.renew(task, now);
        return true;
    }

    /**
     * Applies the retry or recurrence policy and releases ownership atomically.
     * A successful one-time task is removed. An exhausted one-time task is paused.
     *
     * @param claim     attempt being confirmed
     * @param succeeded whether the handler returned normally
     * @return false if ownership was lost before completion
     */
    public boolean complete(final Claim claim, final boolean succeeded) {
        final var task = gateway.lock(claim);
        final var now = gateway.now();
        if (task == null || !task.live(now.minus(properties.leaseDuration()))) {
            return false;
        }
        finish(task, now, succeeded ? Outcome.SUCCESS : Outcome.FAILURE);
        return true;
    }

    /**
     * Rechecks expired leases under lock and treats each confirmed expiry as a failure.
     *
     * @return number of attempts recovered in this transaction
     */
    public int recover() {
        if (registry.names().isEmpty()) {
            return 0;
        }
        final var cutoff = gateway.now().minus(properties.leaseDuration());
        final var keys = gateway.expired(cutoff, registry.limits().recoveryBatchSize());
        if (keys.isEmpty()) {
            return 0;
        }
        final var locked = new ArrayList<LockedTask>(keys.size());
        // A candidate can appear twice in a limited H2 index scan. Never apply a locked version twice.
        for (final var key : new LinkedHashSet<>(keys)) {
            final var task = gateway.lock(key);
            if (task != null) {
                locked.add(task);
            }
        }
        // All rows are stable. Use one fresh database clock reading after the last lock.
        final var now = gateway.now();
        final var threshold = now.minus(properties.leaseDuration());
        int recovered = 0;
        for (final var task : locked) {
            if (task.expired(threshold)) {
                finish(task, now, Outcome.EXPIRED);
                recovered++;
            }
        }
        return recovered;
    }

    /**
     * Retries within budget, otherwise advances the recurrence, deletes successful one-time work or pauses
     * exhausted work. An invalid rule during exhausted expiry recovery is isolated to its row.
     *
     * @param task    state read under the row lock
     * @param now     current database time
     * @param outcome reason the attempt ended
     */
    private void finish(final LockedTask task, final Instant now, final Outcome outcome) {
        final var succeeded = outcome == Outcome.SUCCESS;
        if (!succeeded && task.failures() + 1 < properties.maxAttempts()) {
            final long jitter = registry.limits().retryJitterMillis();
            final long extra = jitter == 0 ? 0 : ThreadLocalRandom.current().nextLong(jitter + 1);
            gateway.retry(task, now, now.plus(properties.retryDelay()).plusMillis(extra));
            return;
        }
        final Instant next;
        try {
            final var schedule = schedule(task.key(), task.recurrence());
            next = schedule == null ? null : nextTime(task.key(), schedule, task.scheduledTime(), now);
        } catch (final DataAccessException | TransactionException databaseFailure) {
            throw databaseFailure;
        } catch (final RuntimeException invalidSchedule) {
            if (outcome != Outcome.EXPIRED) {
                throw invalidSchedule;
            }
            // Only schedule evaluation is isolated. Database failures must still roll back the page.
            // An exhausted, invalid recurrence must leave the expiry scan even with a page size of one.
            LOG.error(
                    "Cannot advance expired task {}, pausing for intervention ({})",
                    task.key().name(),
                    invalidSchedule.getClass().getName()
            );
            gateway.exhaust(task, now);
            return;
        }
        if (next != null) {
            gateway.advance(task, now, next, succeeded);
        } else if (succeeded) {
            gateway.remove(task);
        } else {
            gateway.exhaust(task, now);
        }
    }

    /**
     * Prefers the registered static rule and decodes durable rules only for typed payloads.
     *
     * @param key        definition name and instance ID
     * @param recurrence encoded payload schedule, or {@code null} when absent
     * @return the rule or {@code null} for a one-time instance
     */
    private @Nullable Schedule schedule(final TaskKey key, final @Nullable String recurrence) {
        final var definition = registry.get(key.name());
        if (definition instanceof Task.Recurring recurring) {
            return recurring.schedule();
        }
        if (recurrence == null) {
            return null;
        }
        Schedules.checkLength(recurrence);
        return schedules.get(recurrence);
    }

    /**
     * Checks that a rule advances beyond the completion instant before rearming the row.
     *
     * @param key       definition name and instance ID
     * @param schedule  rule for computing the next due time
     * @param scheduled nominal due time of the occurrence
     * @param now       current database time
     * @return the next due time
     * @throws ScheduleExecutionException if the schedule does not advance
     */
    Instant nextTime(final TaskKey key, final Schedule schedule, final Instant scheduled, final Instant now) {
        final var next = schedule.next(scheduled, now);
        if (!next.isAfter(now)) {
            throw new ScheduleExecutionException("Schedule did not advance for " + key.name());
        }
        return next;
    }

    /**
     * Reason for closing a locked attempt.
     */
    private enum Outcome {
        /**
         * Handler returned normally.
         */
        SUCCESS,
        /**
         * Payload decoding or handler execution failed.
         */
        FAILURE,
        /**
         * Recovery confirmed a stale heartbeat under lock.
         */
        EXPIRED
    }
}
