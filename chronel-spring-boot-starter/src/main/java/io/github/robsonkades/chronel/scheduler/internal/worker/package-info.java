/**
 * Admission, execution, lease renewal and shutdown for the local worker.
 *
 * <p>{@link io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker} groups definitions by
 * scheduler identity and rotates polling across acquisition filters. Each limited
 * task has its own filter and shares its permits across workers using the same
 * registry. A permit covers acquisition through database acknowledgement. Handoffs that never
 * start return their claims without consuming an attempt.
 *
 * <p>Shutdown stops new admissions before waiting for active handlers. Renewal
 * continues during completion. A handler that needs to close the application
 * should use {@link io.github.robsonkades.chronel.scheduler.ChronelShutdown#request()} to avoid
 * waiting on its own execution thread.
 */
@NullMarked
package io.github.robsonkades.chronel.scheduler.internal.worker;

import org.jspecify.annotations.NullMarked;
