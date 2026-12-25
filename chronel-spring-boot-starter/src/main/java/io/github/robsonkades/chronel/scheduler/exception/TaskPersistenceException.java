package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * The queue cannot perform a requested operation with the available persistence capabilities.
 */
public final class TaskPersistenceException extends IllegalStateException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports an unavailable persistence operation.
     *
     * @param message description of the failure
     */
    public TaskPersistenceException(final String message) {
        super(message);
    }

    /**
     * Reports an unavailable persistence operation and preserves the original cause.
     *
     * @param message description of the failure
     * @param cause   underlying failure
     */
    public TaskPersistenceException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
