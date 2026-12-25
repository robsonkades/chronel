/**
 * Use {@link ShipmentPriority} to break a tie between equally due tasks.
 *
 * <p>The {@code priority} profile commits both submissions together and uses one worker.
 * Look for express before standard in the log. With parallel workers, completion order can differ from acquisition order.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.priority;

import org.jspecify.annotations.NullMarked;
