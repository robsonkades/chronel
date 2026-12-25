package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * Several handlers match the input type. Submit the task with an explicit registered definition.
 */
public final class AmbiguousTaskException extends IllegalArgumentException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports a task lookup with multiple matching handlers.
     *
     * @param message description of the failure
     */
    public AmbiguousTaskException(final String message) {
        super(message);
    }
}
