/**
 * Optional Micrometer instrumentation for worker activity and queue depth.
 *
 * <p>Pool meters track acquisition and capacity. Task meters track execution,
 * delay, retries and rejection by definition name and scheduler. Execution timers
 * include decoding and invocation and exclude the later database acknowledgement.
 *
 * <p>{@link io.github.robsonkades.chronel.scheduler.internal.metrics.DatabaseMetrics} samples the entire
 * table on a separate schedule. A scrape reads the latest snapshot without issuing
 * SQL. Select one sampler when a deployment needs a single view of a shared queue.
 */
@NullMarked
package io.github.robsonkades.chronel.scheduler.internal.metrics;

import org.jspecify.annotations.NullMarked;
