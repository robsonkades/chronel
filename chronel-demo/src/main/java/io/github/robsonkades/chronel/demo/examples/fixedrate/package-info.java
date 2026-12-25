/**
 * Publish an index at a fixed rate with {@link ExportIndex}.
 *
 * <p>Use the default {@code pools} profile and check {@code GET /exports} after ten seconds.
 * The index uses the scheduled cadence, so a late completion skips missed slots.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.fixedrate;

import org.jspecify.annotations.NullMarked;
