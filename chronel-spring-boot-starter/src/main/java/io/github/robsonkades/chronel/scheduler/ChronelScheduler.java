package io.github.robsonkades.chronel.scheduler;

import java.time.Instant;

import io.github.robsonkades.uuidv7.UUIDv7;
import org.springframework.transaction.annotation.Transactional;

import io.github.robsonkades.chronel.scheduler.exception.AmbiguousTaskException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskKeyException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskPayloadException;
import io.github.robsonkades.chronel.scheduler.exception.TaskTransactionException;
import io.github.robsonkades.chronel.scheduler.exception.UnregisteredTaskException;
import io.github.robsonkades.chronel.scheduler.internal.Schedules;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;
import io.github.robsonkades.chronel.scheduler.internal.worker.PollSignal;

/**
 * Submits persistent work and controls individual task instances.
 * Inject this Spring bean into the service that owns the application transaction.
 * A rollback also rolls back the submission. A local worker is notified after commit.
 *
 * <p>Overloads that infer the handler require exactly one definition for the
 * runtime class of the input. If several handlers accept the same type, pass the
 * registered {@link Task.OneTime} bean explicitly.
 *
 * <p>For example, given a handler for {@code Invoice}, create two independent instances.
 * {@snippet :
 * Invoice invoice = new Invoice(42);
 * TaskKey once = scheduler.enqueue(invoice);
 * TaskKey recurring = scheduler.scheduleRecurring(invoice, Schedule.fixedDelay(Duration.ofHours(1)));
 * scheduler.pause(recurring);
 *}
 *
 * <p>Execution can be repeated after a failed attempt or a lost lease. Handlers
 * should tolerate duplicate delivery. A key identifies a stored instance for its
 * lifetime. Successful one-time execution removes that instance.
 *
 * <h2>Transaction and payload requirements</h2>
 * <p>Call the injected Spring bean after singleton discovery has finished.
 * Each operation joins the caller's transaction or opens one when needed.
 * A returned key can still be rolled back by the surrounding transaction.
 * The JDBC connection must belong to the queue transaction with auto-commit
 * disabled. A mismatched data source can cause a {@link TaskTransactionException}.
 *
 * <p>Use a non-null input that the registered Jackson codecs can round-trip.
 * Serialization failures can raise {@link tools.jackson.core.JacksonException}.
 * The payload must fit both {@code chronel.payload.max-chars} and the database
 * column. Queue access failures propagate through Spring's
 * {@link org.springframework.dao.DataAccessException} hierarchy.
 *
 * @see ChronelTask
 * @see TaskKey
 */
@Transactional
public class ChronelScheduler {
    /**
     * Performs writes on the transaction-bound queue connection.
     */
    private final TaskGateway gateway;
    /**
     * Resolves the definition and encodes its declared payload type.
     */
    private final TaskRegistry registry;
    /**
     * Supplies the retry budget used when resuming an exhausted row.
     */
    private final ChronelProperties properties;
    /**
     * Wakes a local poller only after the surrounding transaction commits.
     */
    private final PollSignal signal;

    /**
     * Connects application submissions to the queue and the local definition snapshot.
     *
     * @param gateway    queue operations bound to the application's data source
     * @param registry   local task definitions and payload codecs
     * @param properties validated worker settings
     * @param signal     local notification shared by producers and the polling loop
     */
    ChronelScheduler(
            final TaskGateway gateway,
            final TaskRegistry registry,
            final ChronelProperties properties,
            final PollSignal signal
    ) {
        this.gateway = gateway;
        this.registry = registry;
        this.properties = properties;
        this.signal = signal;
    }

    /**
     * Queues a one-time task due immediately according to the database clock.
     *
     * @param input payload to serialize
     * @return the generated task key
     * @throws UnregisteredTaskException   if no handler matches the input type
     * @throws AmbiguousTaskException      if multiple handlers match the input type
     * @throws InvalidTaskPayloadException if the input violates the payload type or size constraints
     */
    public TaskKey enqueue(final Object input) {
        return schedule(input, gateway.now());
    }

    /**
     * Schedules a one-time task with a generated UUIDv7 and priority zero.
     *
     * @param input payload to serialize
     * @param when  earliest execution time, which may be in the past
     * @return the generated task key
     * @throws UnregisteredTaskException   if no handler matches the input type
     * @throws AmbiguousTaskException      if multiple handlers match the input type
     * @throws InvalidTaskPayloadException if the input violates the payload type or size constraints
     */
    public TaskKey schedule(final Object input, final Instant when) {
        return schedule(input, UUIDv7.randomUUIDString(), when);
    }

    /**
     * Schedules a one-time task with a caller-supplied ID and priority zero.
     * Reusing a key while its row exists causes a duplicate-key error.
     *
     * @param input payload to serialize
     * @param id    instance ID following the {@link TaskKey} rules
     * @param when  earliest execution time
     * @return the key combining the inferred definition name and the supplied ID
     * @throws UnregisteredTaskException                               if no handler matches the input type
     * @throws AmbiguousTaskException                                  if multiple handlers match the input type
     * @throws InvalidTaskKeyException                                 if the supplied ID is invalid
     * @throws InvalidTaskPayloadException                             if the input violates the payload type or size constraints
     * @throws org.springframework.dao.DataIntegrityViolationException if the key already exists
     */
    public TaskKey schedule(final Object input, final String id, final Instant when) {
        return submit(registry.forInput(input), id, input, when);
    }

    /**
     * Casts an inferred payload using the registered class before delegating to the typed overload.
     *
     * @param <T>        declared payload type
     * @param definition unique match for the runtime payload class
     * @param id         instance ID within the definition
     * @param input      application payload
     * @param when       earliest execution time
     * @return the inserted instance key
     */
    private <T> TaskKey submit(
            final Task.OneTime<T> definition,
            final String id,
            final Object input,
            final Instant when
    ) {
        final var typedInput = definition.inputType().cast(input);
        return schedule(definition, id, typedInput, when);
    }

    /**
     * Schedules a one-time task for a specific handler with priority zero.
     *
     * @param <T>   payload type
     * @param task  registered handler bean
     * @param id    instance ID within this task definition
     * @param input payload to serialize
     * @param when  earliest execution time
     * @return the key of the new instance
     * @throws UnregisteredTaskException                               if the supplied task is not the registered definition
     * @throws InvalidTaskKeyException                                 if the supplied ID is invalid
     * @throws InvalidTaskPayloadException                             if the input violates the payload type or size constraints
     * @throws org.springframework.dao.DataIntegrityViolationException if the key already exists
     * @see #schedule(Task.OneTime, String, Object, Instant, int)
     */
    public <T> TaskKey schedule(final Task.OneTime<T> task, final String id, final T input, final Instant when) {
        return schedule(task, id, input, when, 0);
    }

    /**
     * Schedules a one-time task with an explicit priority. Workers select earlier
     * due times first. Higher priorities break ties within an acquisition query.
     * Concurrent handlers may finish in a different order. In striped mode
     * the ordering applies within the selected lane. An existing key is never
     * overwritten. Use the same bean instance that Spring registered.
     *
     * @param <T>      payload type
     * @param task     registered handler bean
     * @param id       instance ID that must be unique among stored rows for this definition
     * @param input    payload to serialize
     * @param when     earliest execution time
     * @param priority tie-breaker for equal due times
     * @return the key of the new instance
     * @throws UnregisteredTaskException                               if the supplied task is not the registered definition
     * @throws InvalidTaskKeyException                                 if the supplied ID is invalid
     * @throws InvalidTaskPayloadException                             if the input violates the payload type or size constraints
     * @throws org.springframework.dao.DataIntegrityViolationException if the key already exists
     */
    public <T> TaskKey schedule(
            final Task.OneTime<T> task,
            final String id,
            final T input,
            final Instant when,
            final int priority
    ) {
        final var key = new TaskKey(task.name(), id);
        final var payload = registry.encode(task, input);
        gateway.insert(key, payload, when, priority);
        signal.afterCommit(key.name());
        return key;
    }

    /**
     * Persists a new recurrence for the handler inferred from the input.
     * Each invocation receives its own key, payload and schedule. Equal inputs
     * do not merge. The worker reads the same stored JSON on every attempt.
     * Changes to a decoded object do not update the stored payload.
     *
     * @param input    payload to reuse for each occurrence
     * @param schedule a cron, fixed-rate or fixed-delay rule created by {@link Schedule}
     * @return the key for controlling this recurrence
     * @throws UnregisteredTaskException   if no handler matches the input type
     * @throws AmbiguousTaskException      if multiple handlers match the input type
     * @throws InvalidTaskPayloadException if the input violates the payload type or size constraints
     * @throws InvalidScheduleException    if the schedule cannot be persisted or has no future match
     * @see #scheduleRecurring(Task.OneTime, Object, Schedule)
     */
    public TaskKey scheduleRecurring(final Object input, final Schedule schedule) {
        return submitRecurring(registry.forInput(input), input, schedule);
    }

    /**
     * Binds an inferred definition to its payload before persisting a recurrence.
     *
     * @param <T>      declared payload type
     * @param task     unique definition for the input class
     * @param input    application payload
     * @param schedule rule for computing the next due time
     * @return the new recurrence key
     */
    private <T> TaskKey submitRecurring(final Task.OneTime<T> task, final Object input, final Schedule schedule) {
        return scheduleRecurring(task, task.inputType().cast(input), schedule);
    }

    /**
     * Persists a new recurrence for an explicit handler. The first due time is
     * calculated from the database clock. The worker advances the schedule after
     * a successful occurrence or after its attempts are exhausted.
     * Custom schedule implementations are supported only by {@link Task.Recurring}
     * beans. The encoded rule, including any zone and separators, may occupy
     * at most 4,608 UTF-16 units.
     *
     * @param <T>      payload type
     * @param task     registered handler bean
     * @param input    payload to reuse for each occurrence
     * @param schedule a cron, fixed-rate or fixed-delay rule created by {@link Schedule}
     * @return the generated key for this recurrence
     * @throws UnregisteredTaskException   if the supplied task is not the registered definition
     * @throws InvalidTaskPayloadException if the input violates the payload type or size constraints
     * @throws InvalidScheduleException    if the schedule cannot be persisted or has no future match
     */
    public <T> TaskKey scheduleRecurring(final Task.OneTime<T> task, final T input, final Schedule schedule) {
        final var recurrence = Schedules.encode(schedule);
        final var payload = registry.encode(task, input);
        final var key = new TaskKey(task.name(), UUIDv7.randomUUIDString());
        final var now = gateway.now();
        gateway.insert(key, payload, schedule.next(now, now), 0, recurrence);
        signal.afterCommit(key.name());
        return key;
    }

    /**
     * Prevents further acquisition of an instance. An attempt already claimed can
     * still run to completion. Pausing an already paused instance is safe.
     * A successful one-time attempt can delete its row despite a concurrent
     * pause. A recurring row retains the flag when its next time is computed.
     *
     * @param key key of the instance to pause
     * @return {@code true} if the definition is registered locally and the row exists, even if already paused
     */
    public boolean pause(final TaskKey key) {
        return registry.names().contains(key.name()) && gateway.pause(key);
    }

    /**
     * Makes an instance eligible again at its stored due time. An overdue task can
     * run immediately after commit. Resuming an exhausted one-time task resets
     * its failure count so that it can retry. A successful resume notifies
     * the local worker after commit. Both control operations require a locally
     * registered definition and leave caller authorization to the application.
     *
     * @param key key of the instance to resume
     * @return {@code true} if the definition is registered locally and the row exists, even if already enabled
     */
    public boolean resume(final TaskKey key) {
        if (!registry.names().contains(key.name()) || !gateway.resume(key, properties.maxAttempts())) {
            return false;
        }
        signal.afterCommit(key.name());
        return true;
    }
}
