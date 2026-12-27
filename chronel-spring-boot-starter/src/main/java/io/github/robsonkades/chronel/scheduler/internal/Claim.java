package io.github.robsonkades.chronel.scheduler.internal;

import java.time.Instant;
import java.util.UUID;

import io.github.robsonkades.chronel.scheduler.TaskKey;

/**
 * Represents one acquisition of a stored instance. A fresh token distinguishes attempts even when a completed key
 * is reused.
 *
 * @param key           definition name and instance ID
 * @param token         unique ownership token for this acquisition
 * @param payload       JSON stored for this instance
 * @param executionTime eligible time used to measure dispatch delay
 * @param failures      previous consecutive failures for this occurrence
 * @param lane          physical lane selected by a striped grant, or -1 for ordinary queues
 */
public record Claim(TaskKey key, UUID token, String payload, Instant executionTime, int failures, int lane) {
    /**
     * Creates an ordinary grant with no lane assignment.
     *
     * @param key stored task identity
     * @param token attempt token
     * @param payload stored JSON
     * @param executionTime time at which this attempt became eligible
     * @param failures previous failures
     */
    public Claim(
            final TaskKey key,
            final UUID token,
            final String payload,
            final Instant executionTime,
            final int failures
    ) {
        this(key, token, payload, executionTime, failures, -1);
    }

    // Neither the ownership token nor application data belongs in diagnostics.

    /**
     * Limits diagnostics to the definition name and failure count.
     *
     * @return a description omitting the instance ID, token and payload
     */
    @Override
    public String toString() {
        return "Claim[task=" + key.name() + ", failures=" + failures + "]";
    }

    /**
     * Creates an attempt without timing history, using the epoch and zero prior failures.
     *
     * @param key     definition name and instance ID
     * @param token   token granted for this attempt
     * @param payload JSON stored for this instance
     */
    public Claim(final TaskKey key, final UUID token, final String payload) {
        this(key, token, payload, Instant.EPOCH, 0);
    }
}
