package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

import io.github.robsonkades.chronel.scheduler.TaskKey;

/**
 * Captures state under a row lock. Lease checks use a fresh clock reading after the lock is acquired.
 *
 * @param key           definition name and instance ID
 * @param scheduledTime nominal due time before any retries
 * @param paused        whether future acquisition is disabled
 * @param failures      consecutive failures for this occurrence
 * @param heartbeat     last renewal time, or {@code null} for an unclaimed row
 * @param version       expected version for the next conditional write
 * @param recurrence    encoded payload schedule, or {@code null} when absent
 */
public record LockedTask(TaskKey key, Instant scheduledTime, boolean paused, int failures, @Nullable Instant heartbeat,
                         long version, @Nullable String recurrence) {
    /**
     * Checks that the current claim has a heartbeat strictly newer than the cutoff.
     *
     * @param cutoff inclusive expiry threshold
     * @return whether the lease is live
     */
    boolean live(final Instant cutoff) {
        return heartbeat != null && heartbeat.isAfter(cutoff);
    }

    /**
     * Includes the cutoff instant in expiry checks and ignores unclaimed rows.
     *
     * @param cutoff inclusive expiry threshold
     * @return whether this claim needs recovery
     */
    boolean expired(final Instant cutoff) {
        return heartbeat != null && !heartbeat.isAfter(cutoff);
    }
}
