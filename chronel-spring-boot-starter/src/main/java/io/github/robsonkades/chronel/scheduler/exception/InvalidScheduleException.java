package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * A schedule is invalid, cannot be persisted, or has no future occurrence.
 */
public final class InvalidScheduleException extends IllegalArgumentException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports an invalid scheduling rule.
     *
     * @param message description of the failure
     */
    public InvalidScheduleException(final String message) {
        super(message);
    }

    /**
     * Reports an invalid scheduling rule and preserves the original cause.
     *
     * @param message description of the failure
     * @param cause   underlying failure
     */
    public InvalidScheduleException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
