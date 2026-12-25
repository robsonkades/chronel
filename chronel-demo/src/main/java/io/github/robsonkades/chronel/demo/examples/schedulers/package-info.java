/**
 * Route tasks by scheduler name, qualifier or application default.
 *
 * <p>Under {@code pools}, {@link QuarterlyExports} selects the two-thread pool by its {@code finance} qualifier.
 * The export index selects the same bean by name. Check the {@code SCHED-} thread prefix and download {@code GET /exports/1.csv}.
 * Compare the {@code single}, {@code primary}, {@code boot}, {@code native} and {@code virtual} profiles with {@link SchedulerConfiguration}.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.schedulers;

import org.jspecify.annotations.NullMarked;
