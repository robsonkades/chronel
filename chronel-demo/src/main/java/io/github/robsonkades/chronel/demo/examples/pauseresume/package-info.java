/**
 * Control an individual recurring instance with {@link ScheduleControls}.
 *
 * <p>Send {@code POST /jobs/customers/456/pause} and compare statement timestamps for customers 456 and 123.
 * An active execution can finish. Use {@code POST /jobs/customers/456/resume} to make the stored instance eligible again.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.pauseresume;

import org.jspecify.annotations.NullMarked;
