package io.github.robsonkades.chronel.scheduler.exception;

import java.io.Serial;

/**
 * A scheduler setting is invalid or incompatible with the selected database.
 */
public final class ChronelConfigurationException extends IllegalArgumentException {
    /**
     * Serialization version for this exception.
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Reports an invalid scheduler setting.
     *
     * @param message description of the failure
     */
    public ChronelConfigurationException(final String message) {
        super(message);
    }
}
