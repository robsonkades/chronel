package io.github.robsonkades.chronel.scheduler;

import java.util.Objects;

import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskDefinitionException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskKeyException;
import io.github.robsonkades.chronel.scheduler.internal.TaskIdentifiers;

/**
 * A task definition registered as a Spring bean. Give each definition a unique,
 * stable name so workers can resolve rows written by earlier application versions.
 *
 * <p>Use a bean when you need to select a handler explicitly. For example,
 * inject the following bean into a service and pass it to
 * {@link ChronelScheduler#schedule(Task.OneTime, String, Object, java.time.Instant)}.
 * {@snippet :
 * @Bean
 * Task.OneTime<String> archive() {
 *     return new Task.OneTime<>("archive", String.class, System.out::println);
 * }
 *}
 *
 * @see ChronelTask
 * @see ChronelScheduled
 */
public sealed interface Task {
    /**
     * Returns the definition name shared by all its instances.
     *
     * @return the name stored in {@link TaskKey#name()}
     */
    String name();

    /**
     * Synchronous work performed for one attempt. Different instances can run concurrently.
     * Complete any required side effects before returning. A retry after lease
     * loss can overlap with a previous attempt that ignored interruption.
     *
     * @param <T> payload type
     */
    @FunctionalInterface
    interface Handler<T> {
        /**
         * Performs the work before returning control to the worker.
         *
         * @param input payload deserialized for this attempt
         * @throws Exception to report a failed attempt to the worker
         */
        void run(final T input) throws Exception;
    }

    /**
     * Typed handler for one-time submissions and independently scheduled recurring payloads.
     * Keep the registered bean instance for explicit submissions. Constructing
     * another definition with the same name does not register it. Encoding
     * uses the declared type, so fields present only on a subclass may be omitted.
     *
     * @param <T>       payload type
     * @param name      definition name following the {@link TaskKey} rules
     * @param inputType reference type used to decode stored JSON, such as {@code Integer.class} for an integer
     * @param handler   synchronous handler invoked for each attempt
     * @see ChronelScheduler#scheduleRecurring(Task.OneTime, Object, Schedule)
     */
    record OneTime<T>(String name, Class<T> inputType, Handler<T> handler) implements Task {
        /**
         * Creates a payload handler definition.
         *
         * @throws InvalidTaskKeyException        if the name is invalid
         * @throws InvalidTaskDefinitionException if the input type is primitive
         */
        public OneTime {
            TaskIdentifiers.validateName(name);
            Objects.requireNonNull(inputType, "inputType");
            Objects.requireNonNull(handler, "handler");
            if (inputType.isPrimitive()) {
                throw new InvalidTaskDefinitionException("Task input must be a reference type");
            }
        }
    }

    /**
     * A recurring definition without a payload. Worker startup creates the instance
     * with ID {@code recurring} if absent and preserves any existing instance.
     * The scheduling rule is supplied by the application on every startup.
     * Custom implementations must return a time strictly after completion.
     *
     * @param name     definition name following the {@link TaskKey} rules
     * @param schedule rule for the first and subsequent occurrences
     * @param handler  synchronous action invoked for each attempt
     */
    record Recurring(String name, Schedule schedule, Runnable handler) implements Task {
        /**
         * Creates a recurring definition.
         *
         * @throws InvalidTaskKeyException if the name is invalid
         */
        public Recurring {
            TaskIdentifiers.validateName(name);
            Objects.requireNonNull(schedule, "schedule");
            Objects.requireNonNull(handler, "handler");
        }
    }
}
