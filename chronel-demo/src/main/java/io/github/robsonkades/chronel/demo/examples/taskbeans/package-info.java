/**
 * Register handlers as Spring beans with {@link AccountTasks}.
 *
 * <p>The {@code beans} profile uses two definitions for one input type. Selecting each bean explicitly
 * routes account 456 to the correct query. Look for open invoice 1002 and paid invoice 1005 in the log.
 * A separate recurring bean counts unpaid invoices without a payload.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.taskbeans;

import org.jspecify.annotations.NullMarked;
