package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * The queue connection cannot safely participate in the current transaction.
 */
public final class TaskTransactionException extends IllegalStateException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports a queue write outside the required transaction.
     *
     * @param message description of the failure
     */
    public TaskTransactionException(final String message) {
        super(message);
    }
}
