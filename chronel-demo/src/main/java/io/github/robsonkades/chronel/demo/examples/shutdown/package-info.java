/**
 * Request graceful shutdown from a handler with {@link EndOfDay}.
 *
 * <p>Run the {@code shutdown} profile by itself. It starts without an HTTP server, logs the sum of payments
 * and requests closure of the entire application. The handler returns so the worker can finish its transaction.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.shutdown;

import org.jspecify.annotations.NullMarked;
