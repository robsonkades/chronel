/**
 * Internal representations shared by the registry, persistence layer and worker.
 *
 * <p>A {@link io.github.robsonkades.chronel.scheduler.TaskKey} identifies a stored row.
 * A {@link io.github.robsonkades.chronel.scheduler.internal.Claim} identifies one attempt and carries
 * a fresh token, even if a later submission reuses the same key.
 * {@link io.github.robsonkades.chronel.scheduler.internal.Schedules} encodes and validates the timing
 * rule for a typed recurrence separately from the JSON payload.
 *
 * <p>These types are implementation details. Applications submit work through
 * {@link io.github.robsonkades.chronel.scheduler.ChronelScheduler}.
 */
@NullMarked
package io.github.robsonkades.chronel.scheduler.internal;

import org.jspecify.annotations.NullMarked;
