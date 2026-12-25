package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * A task handler or its declared input type cannot be registered.
 */
public final class InvalidTaskDefinitionException extends IllegalArgumentException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports a handler contract violation.
     *
     * @param message description of the failure
     */
    public InvalidTaskDefinitionException(final String message) {
        super(message);
    }
}
