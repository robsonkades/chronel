package io.github.robsonkades.chronel.cron.exception;

import java.io.Serial;

/**
 * The cron expression violates the supported syntax or parser limits.
 */
public final class InvalidCronExpressionException extends IllegalArgumentException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports a rejected cron expression.
     *
     * @param message description of the failure
     */
    public InvalidCronExpressionException(final String message) {
        super(message);
    }

    /**
     * Reports a rejected cron expression and preserves the original cause.
     *
     * @param message description of the failure
     * @param cause   underlying failure
     */
    public InvalidCronExpressionException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
