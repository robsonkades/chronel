package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * A task name or instance ID violates the length or character restrictions.
 */
public final class InvalidTaskKeyException extends IllegalArgumentException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports an invalid task name or instance ID.
     *
     * @param message description of the failure
     */
    public InvalidTaskKeyException(final String message) {
        super(message);
    }
}
