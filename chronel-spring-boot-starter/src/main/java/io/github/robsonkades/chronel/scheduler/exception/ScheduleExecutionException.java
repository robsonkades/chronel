package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * A registered schedule failed to advance past the completion time.
 */
public final class ScheduleExecutionException extends IllegalStateException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports a schedule that failed to advance.
     *
     * @param message description of the failure
     */
    public ScheduleExecutionException(final String message) {
        super(message);
    }
}
