package io.github.robsonkades.chronel.scheduler;

import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskKeyException;
import io.github.robsonkades.chronel.scheduler.internal.TaskIdentifiers;

/**
 * Identifies one stored task by the pair of columns {@code task_name} and {@code task_id}.
 * Each component must contain 1 to 128 ASCII letters, digits or characters from {@code _.:-}.
 * The same ID may appear under different task names.
 *
 * <p>Both components are case-sensitive. An instance retains its key through
 * retries and recurring occurrences. Successful one-time completion removes
 * the row, allowing the same key to be reused. A saved key can then refer to
 * the replacement row. Authorize pause and resume against the current instance.
 *
 * <p>For a static schedule named {@code month-end}, the stored key is
 * {@code new TaskKey("month-end", "recurring")}. Typed recurrences receive
 * distinct generated IDs from {@link ChronelScheduler#scheduleRecurring(Object, Schedule)}.
 *
 * @param name registered task definition
 * @param id   instance ID within the definition
 * @see ChronelScheduler#pause(TaskKey)
 * @see ChronelScheduler#resume(TaskKey)
 */
public record TaskKey(String name, String id) {
    /**
     * Validates both parts of the key.
     *
     * @throws InvalidTaskKeyException if either component violates the length or character rules
     */
    public TaskKey {
        TaskIdentifiers.validateName(name);
        TaskIdentifiers.validateId(id);
    }
}
