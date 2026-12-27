package io.github.robsonkades.chronel.scheduler.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;

import io.github.robsonkades.chronel.cron.CronExpression;
import io.github.robsonkades.chronel.cron.exception.InvalidCronExpressionException;
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;

/**
 * Only built-in schedules have a durable representation. Never serialize application code.
 */
public final class Schedules {
    // Includes the rule name, zone and separators in addition to the cron expression.
    /**
     * Maximum UTF-16 length including the rule tag, separators and zone.
     */
    private static final int MAX_STORED_LENGTH = 4608;

    /**
     * Groups the codecs for the built-in schedule implementations.
     */
    private Schedules() {
    }

    /**
     * Evaluates the next calendar match strictly after completion.
     *
     * @param expression parsed seconds-first expression
     * @param zone       zone in which to evaluate calendar fields
     */
    private record Cron(CronExpression expression, ZoneId zone) implements Schedule {
        @Override
        public Instant next(final Instant scheduled, final Instant completed) {
            final var match = expression.next(completed.atZone(zone));
            if (match == null) {
                throw new InvalidScheduleException("No future match for expression " + expression);
            }
            return match.toInstant();
        }
    }

    /**
     * Measures each wait from completion of the previous occurrence.
     *
     * @param delay positive wait between occurrences
     */
    private record Delay(Duration delay) implements Schedule {
        @Override
        public Instant next(final Instant scheduled, final Instant completed) {
            return completed.plus(delay);
        }
    }

    /**
     * Preserves the nominal cadence across retries and missed occurrences.
     *
     * @param interval spacing of successive nominal times
     */
    private record Rate(Duration interval) implements Schedule {
        @Override
        public Instant next(final Instant scheduled, final Instant completed) {
            final var elapsed = Duration.between(scheduled, completed);
            if (!elapsed.isNegative() && elapsed.compareTo(interval) < 0) {
                return scheduled.plus(interval);
            }
            final var periods = elapsed.dividedBy(interval) + 1;
            return scheduled.plus(interval.multipliedBy(periods));
        }
    }

    /**
     * Parses a calendar rule while retaining its zone for persistence.
     *
     * @param expression cron expression or supported macro
     * @param zone       calendar time zone
     * @return a zone-aware schedule
     * @throws InvalidScheduleException if parsing fails
     */
    public static Schedule cron(final String expression, final ZoneId zone) {
        try {
            return new Cron(CronExpression.parse(expression), Objects.requireNonNull(zone, "zone"));
        } catch (final InvalidCronExpressionException cause) {
            throw new InvalidScheduleException(
                    Objects.requireNonNullElse(
                            cause.getMessage(),
                            "Invalid cron expression"
                    ), cause
            );
        }
    }

    /**
     * Builds a rule relative to completion.
     *
     * @param delay wait after completion
     * @return a delay schedule
     * @throws InvalidScheduleException if the wait is shorter than one millisecond
     */
    public static Schedule fixedDelay(final Duration delay) {
        validateInterval(delay);
        return new Delay(delay);
    }

    /**
     * Builds a rule anchored to nominal due times.
     *
     * @param interval period between nominal occurrences
     * @return a rate schedule that skips missed slots
     * @throws InvalidScheduleException if the period is shorter than one millisecond
     */
    public static Schedule fixedRate(final Duration interval) {
        validateInterval(interval);
        return new Rate(interval);
    }

    /**
     * Enforces the minimum interval shared by both duration rules.
     *
     * @param interval requested cadence
     * @throws InvalidScheduleException for intervals below one millisecond
     */
    private static void validateInterval(final Duration interval) {
        if (interval.compareTo(Duration.ofMillis(1)) < 0) {
            throw new InvalidScheduleException("interval must be at least 1 ms, got " + interval);
        }
    }

    /**
     * Identifies schedules that can safely run inside a shared completion transaction.
     *
     * @param schedule definition to classify
     * @return whether Chronel supplies the implementation
     */
    public static boolean builtIn(final Schedule schedule) {
        return schedule instanceof Rate || schedule instanceof Delay || schedule instanceof Cron;
    }

    /**
     * Encodes the rule tag followed by its ISO duration or its zone and cron expression.
     *
     * @param schedule rule for computing the next due time
     * @return the text stored in the recurrence column
     * @throws InvalidScheduleException for custom implementations or oversized encodings
     */
    public static String encode(final Schedule schedule) {
        final var value = switch (schedule) {
            case Rate rate -> "rate " + rate.interval();
            case Delay delay -> "delay " + delay.delay();
            case Cron cron -> "cron " + cron.zone().getId() + " " + cron.expression();
            default -> throw new InvalidScheduleException(
                    "scheduleRecurring requires Schedule.cron, Schedule.fixedRate or Schedule.fixedDelay");
        };
        checkLength(value);
        return value;
    }

    /**
     * Bounds the work done before parsing or caching a stored rule.
     *
     * @param value encoded rule
     * @throws InvalidScheduleException if the encoding exceeds 4,608 UTF-16 units
     */
    public static void checkLength(final String value) {
        if (value.length() > MAX_STORED_LENGTH) {
            throw new InvalidScheduleException("Stored recurrence exceeds " + MAX_STORED_LENGTH + " characters");
        }
    }

    /**
     * Reconstructs a built-in rule, leaving spaces in the cron expression intact.
     *
     * @param value text previously produced by {@link #encode}
     * @return the rule to apply at completion
     * @throws InvalidScheduleException    if the tag, interval, expression or length is invalid
     * @throws java.time.DateTimeException if the stored duration or zone cannot be parsed
     */
    public static Schedule decode(final String value) {
        checkLength(value);
        final var parts = value.split(" ", 3);
        if (parts.length == 2 && parts[0].equals("rate")) {
            return fixedRate(Duration.parse(parts[1]));
        }
        if (parts.length == 2 && parts[0].equals("delay")) {
            return fixedDelay(Duration.parse(parts[1]));
        }
        if (parts.length == 3 && parts[0].equals("cron")) {
            return cron(parts[2], ZoneId.of(parts[1]));
        }
        throw new InvalidScheduleException("Invalid stored recurrence");
    }
}
