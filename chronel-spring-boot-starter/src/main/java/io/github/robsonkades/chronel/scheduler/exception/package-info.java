/**
 * Failures during task registration, scheduling, and queue operations.
 *
 * <p>When inferring a task from its input, handle {@link io.github.robsonkades.chronel.scheduler.exception.AmbiguousTaskException}
 * by supplying the registered task explicitly. An {@link io.github.robsonkades.chronel.scheduler.exception.UnregisteredTaskException}
 * means the requested definition or input type has no registered match.
 *
 * <p>Invalid arguments extend {@link IllegalArgumentException}. Registry, transaction,
 * persistence, and execution failures extend {@link IllegalStateException}.
 * Spring data access errors and Jackson serialization failures retain their original types.
 */
@NullMarked
package io.github.robsonkades.chronel.scheduler.exception;

import org.jspecify.annotations.NullMarked;
