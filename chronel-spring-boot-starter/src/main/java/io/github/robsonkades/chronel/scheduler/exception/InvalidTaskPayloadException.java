package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * The task input has an incompatible type, encodes a null value, or exceeds the configured size limit.
 */
public final class InvalidTaskPayloadException extends IllegalArgumentException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports a rejected task input without including the payload.
     *
     * @param message description of the failure
     */
    public InvalidTaskPayloadException(final String message) {
        super(message);
    }
}
