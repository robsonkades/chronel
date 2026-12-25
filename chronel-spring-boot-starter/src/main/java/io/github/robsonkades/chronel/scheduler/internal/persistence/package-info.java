/**
 * JDBC queue operations and the transactional boundaries of a worker.
 *
 * <p>{@link io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore} owns the worker's
 * transactions. {@link io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway} supplies
 * clock reads, locking and writes for the selected database. The same gateway can
 * operate in a producer's transaction during submission.
 *
 * <p>Acquisition grants each locked row a unique attempt token. Renewal and completion
 * recheck ownership under lock. Expiry scans only find candidates, so recovery
 * locks the row again and compares its latest heartbeat against a fresh cutoff.
 * Batch completion checks freshness after locking all matching rows.
 */
@NullMarked
package io.github.robsonkades.chronel.scheduler.internal.persistence;

import org.jspecify.annotations.NullMarked;
