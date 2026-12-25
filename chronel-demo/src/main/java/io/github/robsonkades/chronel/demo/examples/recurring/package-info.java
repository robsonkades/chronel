/**
 * Use {@link CustomerStatements} to run the same typed handler on three independent schedules.
 *
 * <p>Customer 123 uses a five-second fixed rate, 456 waits eight seconds after completion, and 789 follows a cron expression in São Paulo.
 * Compare {@code GET /jobs/customers} with {@code GET /jobs/customers/456/statement} to distinguish a stored task key from the latest result.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.recurring;

import org.jspecify.annotations.NullMarked;
