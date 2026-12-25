/**
 * Implement a calendar rule with {@link SettlementSchedule} and register it as a recurring bean.
 *
 * <p>Run the {@code custom} profile to preview the next 09:00 settlement in São Paulo.
 * The worker needs the Java rule at startup. Only built-in rules can be persisted with {@code scheduleRecurring}.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.customschedule;

import org.jspecify.annotations.NullMarked;
