package io.github.robsonkades.chronel.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;
import io.github.robsonkades.chronel.scheduler.internal.Schedules;

/**
 * Calculates the next occurrence of a recurring task.
 * Use the factories on this interface for schedules persisted with a payload.
 * A {@link Task.Recurring} bean can also use a custom implementation.
 *
 * <p>For a one-minute interval, an occurrence due at 10:00 that finishes at 10:03:20
 * runs next at 10:04:00 with a fixed rate and at 10:04:20 with a fixed delay.
 *
 * <p>Both interval rules wait one full interval for their first occurrence.
 * A cron rule starts at the next matching local calendar time. Each rule
 * skips elapsed occurrences when advancing after success or exhaustion.
 * {@snippet :
 * Schedule monthly = Schedule.cron("0 0 9 L * ?", ZoneId.of("America/Sao_Paulo"));
 * Schedule hourly = Schedule.fixedRate(Duration.ofHours(1));
 * Schedule afterWork = Schedule.fixedDelay(Duration.ofMinutes(20));
 *}
 *
 * <p>For static recurrences a custom rule may be evaluated on different
 * workers, including during recovery. Base it on the supplied instants
 * and avoid side effects during calculation.
 *
 * @see ChronelScheduler#scheduleRecurring(Object, Schedule)
 */
@FunctionalInterface
public interface Schedule {
    /**
     * Calculates the first due time or advances a completed occurrence.
     * Both arguments equal the registration time for the first calculation.
     * Retries preserve the original scheduled time.
     *
     * @param scheduled nominal due time of the current occurrence
     * @param completed time at which the occurrence finished or exhausted its attempts
     * @return an instant strictly after {@code completed}
     * @throws InvalidScheduleException if a cron expression has no future match
     */
    Instant next(final Instant scheduled, final Instant completed);

    /**
     * Matches local calendar times in the supplied zone, starting after completion.
     * A valid expression with no future match fails when {@link #next} is called.
     *
     * @param expression six fields starting with seconds, or a macro such as {@code @daily}
     * @param zone       time zone for evaluating the expression
     * @return a schedule that skips missed matches
     * @throws InvalidScheduleException if the expression is invalid
     * @see io.github.robsonkades.chronel.cron.CronExpression#parse(String)
     */
    static Schedule cron(final String expression, final ZoneId zone) {
        return Schedules.cron(expression, zone);
    }

    /**
     * Waits the full delay after registration and after each completed occurrence.
     *
     * @param delay time between completion and the next due time
     * @return a schedule relative to completion
     * @throws InvalidScheduleException if the delay is less than one millisecond
     */
    static Schedule fixedDelay(final Duration delay) {
        return Schedules.fixedDelay(delay);
    }

    /**
     * Advances by whole intervals from the scheduled time, skipping elapsed slots.
     * The first occurrence is due one interval after registration.
     *
     * @param interval spacing between nominal due times
     * @return a schedule anchored to the original cadence
     * @throws InvalidScheduleException if the interval is less than one millisecond
     */
    static Schedule fixedRate(final Duration interval) {
        return Schedules.fixedRate(interval);
    }
}
