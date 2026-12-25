package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * Task discovery is incomplete or the registered definitions are inconsistent.
 */
public final class TaskRegistryException extends IllegalStateException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports an inconsistent or incomplete task registry.
     *
     * @param message description of the failure
     */
    public TaskRegistryException(final String message) {
        super(message);
    }
}
