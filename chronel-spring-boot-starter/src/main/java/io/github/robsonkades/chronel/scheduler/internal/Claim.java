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
 */
public record Claim(TaskKey key, UUID token, String payload, Instant executionTime, int failures) {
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
