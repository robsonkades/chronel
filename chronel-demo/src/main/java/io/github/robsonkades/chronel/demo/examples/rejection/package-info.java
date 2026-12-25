/**
 * Observe rejection before a handler starts with {@link RejectOnceScheduler}.
 *
 * <p>Enable the {@code reject} profile and look for a scheduler rejection followed by execution on a {@code RETRY-} thread.
 * Chronel releases the unstarted claim without spending a handler retry.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.rejection;

import org.jspecify.annotations.NullMarked;
