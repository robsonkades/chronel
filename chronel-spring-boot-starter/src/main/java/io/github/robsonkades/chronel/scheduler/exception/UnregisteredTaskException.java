package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * No registered task matches the requested name, input type, or definition instance.
 */
public final class UnregisteredTaskException extends IllegalArgumentException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports a task lookup with no registered match.
     *
     * @param message description of the failure
     */
    public UnregisteredTaskException(final String message) {
        super(message);
    }
}
