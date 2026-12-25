package io.github.robsonkades.chronel.scheduler.internal;

import java.util.regex.Pattern;

import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskKeyException;

/**
 * Shared by public keys and the validated, immutable PostgreSQL name filter.
 */
public final class TaskIdentifiers {
    /**
     * Case-sensitive alphabet shared by both columns of the composite task key.
     */
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");

    /**
     * Restricts validation to the static entry points.
     */
    private TaskIdentifiers() {
    }

    /**
     * Checks a definition name before using it as a persistent identifier.
     *
     * @param name registered definition name
     * @throws InvalidTaskKeyException if the name violates the task key alphabet or length
     */
    public static void validateName(final String name) {
        if (!KEY.matcher(name).matches()) {
            throw new InvalidTaskKeyException("Invalid task name");
        }
    }

    /**
     * Checks an instance ID independently of its definition name.
     *
     * @param id instance ID within the definition
     * @throws InvalidTaskKeyException if the ID violates the task key alphabet or length
     */
    public static void validateId(final String id) {
        if (!KEY.matcher(id).matches()) {
            throw new InvalidTaskKeyException("Invalid task ID");
        }
    }
}
