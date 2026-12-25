/*
 * Copyright 2002-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Adapted from Spring Framework's org.springframework.scheduling.support.QuartzCronField
 * (https://github.com/spring-projects/spring-framework), under the same license. Changes: moved
 * to this package; dropped the org.springframework.util.Assert dependency (Assert in this
 * package covers the same call) — org.jspecify.annotations.Nullable is back, now that this
 * project depends on JSpecify directly. ONE functional divergence: nextOrSame() retries the
 * roll-forward in a loop against the seed instead of once, so that next() cannot return its own
 * argument for "L-n" day-of-month expressions (upstream defect, reproduced against 7.0.8 — see
 * the Javadoc on that method).
 */
package io.github.robsonkades.chronel.cron;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.temporal.ChronoField;
import java.time.temporal.ChronoUnit;
import java.time.temporal.Temporal;
import java.time.temporal.TemporalAdjuster;
import java.time.temporal.TemporalAdjusters;

import org.jspecify.annotations.Nullable;

/**
 * Extension of {@link CronField} for
 * <a href="https://www.quartz-scheduler.org">Quartz</a>-specific fields.
 * Created using the {@code parse*} methods.
 *
 * <p>Supports a Quartz day-of-month/week field with an L/# expression. Follows
 * common cron conventions in every other respect, including 0-6 for SUN-SAT
 * (plus 7 for SUN as well). Note that Quartz deviates from the day-of-week
 * convention in cron through 1-7 for SUN-SAT whereas this strictly follows
 * cron even in combination with the optional Quartz-specific L/# expressions.
 */
final class QuartzCronField extends CronField {

    /** A bounded calendar search can exhaust its attempts without finding a match. */
    @FunctionalInterface
    private interface CronAdjuster {
        @Nullable Temporal adjustInto(final Temporal temporal);
    }

    private final CronAdjuster adjuster;

    private final String value;


    private QuartzCronField(final Type type, final CronAdjuster adjuster, final String value) {
        super(type);
        this.adjuster = adjuster;
        this.value = value;
    }


    /**
     * Determine whether the given value is a Quartz day-of-month field.
     */
    public static boolean isQuartzDaysOfMonthField(final String value) {
        return value.contains("L") || value.contains("W");
    }

    /**
     * Parse the given value into a days of months {@code QuartzCronField},
     * the fourth entry of a cron expression.
     * <p>Expects a "L" or "W" in the given value.
     */
    public static QuartzCronField parseDaysOfMonth(final String value) {
        final var last = value.lastIndexOf('L');
        if (last != -1) {
            if (last != 0) {
                throw new IllegalArgumentException("Unrecognized characters before 'L' in '" + value + "'");
            }
            if (value.equals("LW")) {
                return new QuartzCronField(Type.DAY_OF_MONTH, lastWeekdayOfMonth(), value);
            }
            if (value.equals("L")) {
                return new QuartzCronField(Type.DAY_OF_MONTH, lastDayOfMonth(), value);
            }
            final var offset = Integer.parseInt(value, 1, value.length(), 10);
            if (offset >= 0) {
                throw new IllegalArgumentException("Offset '" + offset + " should be < 0 '" + value + "'");
            }
            return new QuartzCronField(Type.DAY_OF_MONTH, lastDayWithOffset(offset), value);
        }
        final var weekday = value.lastIndexOf('W');
        if (weekday != -1) {
            if (weekday == 0) {
                throw new IllegalArgumentException("No day-of-month before 'W' in '" + value + "'");
            }
            if (weekday != value.length() - 1) {
                throw new IllegalArgumentException("Unrecognized characters after 'W' in '" + value + "'");
            }
            final var dayOfMonth = Type.DAY_OF_MONTH.checkValidValue(Integer.parseInt(value, 0, weekday, 10));
            return new QuartzCronField(Type.DAY_OF_MONTH, weekdayNearestTo(dayOfMonth), value);
        }
        throw new IllegalArgumentException("No 'L' or 'W' found in '" + value + "'");
    }

    /**
     * Determine whether the given value is a Quartz day-of-week field.
     */
    public static boolean isQuartzDaysOfWeekField(final String value) {
        return value.contains("L") || value.contains("#");
    }

    /**
     * Parse the given value into a days of week {@code QuartzCronField},
     * the sixth entry of a cron expression.
     * <p>Expects a "L" or "#" in the given value.
     */
    public static QuartzCronField parseDaysOfWeek(final String value) {
        final var last = value.lastIndexOf('L');
        if (last != -1) {
            if (last != value.length() - 1) {
                throw new IllegalArgumentException("Unrecognized characters after 'L' in '" + value + "'");
            }
            if (last == 0) {
                throw new IllegalArgumentException("No day-of-week before 'L' in '" + value + "'");
            }
            final var dayOfWeek = parseDayOfWeek(value.substring(0, last));
            return new QuartzCronField(Type.DAY_OF_WEEK, lastInMonth(dayOfWeek), value);
        }
        final var hash = value.lastIndexOf('#');
        if (hash != -1) {
            if (hash == 0) {
                throw new IllegalArgumentException("No day-of-week before '#' in '" + value + "'");
            }
            if (hash == value.length() - 1) {
                throw new IllegalArgumentException("No ordinal after '#' in '" + value + "'");
            }
            final var dayOfWeek = parseDayOfWeek(value.substring(0, hash));
            final var ordinal = Integer.parseInt(value, hash + 1, value.length(), 10);
            if (ordinal <= 0) {
                throw new IllegalArgumentException("Ordinal '" + ordinal + "' in '" + value +
                        "' must be positive number ");
            }
            return new QuartzCronField(Type.DAY_OF_WEEK, dayOfWeekInMonth(ordinal, dayOfWeek), value);
        }
        throw new IllegalArgumentException("No 'L' or '#' found in '" + value + "'");
    }

    private static DayOfWeek parseDayOfWeek(final String value) {
        final var dayOfWeek = Integer.parseInt(value);
        try {
            return dayOfWeek == 0 ? DayOfWeek.SUNDAY : DayOfWeek.of(dayOfWeek);
        } catch (final DateTimeException ex) {
            throw new IllegalArgumentException(ex.getMessage() + " '" + value + "'", ex);
        }
    }

    /**
     * Returns an adjuster that resets to midnight.
     */
    private static TemporalAdjuster atMidnight() {
        return temporal -> {
            if (temporal.isSupported(ChronoField.NANO_OF_DAY)) {
                return temporal.with(ChronoField.NANO_OF_DAY, 0);
            } else {
                return temporal;
            }
        };
    }

    /**
     * Returns an adjuster that returns a new temporal set to the last
     * day of the current month at midnight.
     */
    private static CronAdjuster lastDayOfMonth() {
        final var adjuster = TemporalAdjusters.lastDayOfMonth();
        return temporal -> {
            final var result = adjuster.adjustInto(temporal);
            return rollbackToMidnight(temporal, result);
        };
    }

    /**
     * Returns an adjuster that returns the last weekday of the month.
     */
    private static CronAdjuster lastWeekdayOfMonth() {
        final var adjuster = TemporalAdjusters.lastDayOfMonth();
        return temporal -> {
            final var lastDom = adjuster.adjustInto(temporal);
            final Temporal result;
            final var dow = lastDom.get(ChronoField.DAY_OF_WEEK);
            if (dow == 6) {  // Saturday
                result = lastDom.minus(1, ChronoUnit.DAYS);
            } else if (dow == 7) {  // Sunday
                result = lastDom.minus(2, ChronoUnit.DAYS);
            } else {
                result = lastDom;
            }
            return rollbackToMidnight(temporal, result);
        };
    }

    /**
     * Returns a temporal adjuster that finds the nth-to-last day of the month.
     *
     * @param offset the negative offset, i.e. -3 means third-to-last
     * @return a nth-to-last day-of-month adjuster
     */
    private static CronAdjuster lastDayWithOffset(final int offset) {
        if (offset >= 0) {
            throw new IllegalArgumentException("Offset should be < 0");
        }
        final var adjuster = TemporalAdjusters.lastDayOfMonth();
        return temporal -> {
            final var result = adjuster.adjustInto(temporal).plus(offset, ChronoUnit.DAYS);
            return rollbackToMidnight(temporal, result);
        };
    }

    /**
     * Returns a temporal adjuster that finds the weekday nearest to the given
     * day-of-month. If {@code dayOfMonth} falls on a Saturday, the date is
     * moved back to Friday; if it falls on a Sunday or the first of the month is a Saturday,
     * it is moved forward to Monday.
     *
     * @param dayOfMonth the goal day-of-month
     * @return the weekday-nearest-to adjuster
     */
    private static CronAdjuster weekdayNearestTo(final int dayOfMonth) {
        return temporal -> {
            var candidate = temporal;
            int current = Type.DAY_OF_MONTH.get(candidate);
            var dayOfWeek = DayOfWeek.from(candidate);

            if ((current == dayOfMonth && isWeekday(dayOfWeek)) ||  // dayOfMonth is a weekday
                    (dayOfWeek == DayOfWeek.FRIDAY && current == dayOfMonth - 1) ||  // dayOfMonth is a Saturday, so Friday before
                    (dayOfWeek == DayOfWeek.MONDAY && current == dayOfMonth + 1) ||  // dayOfMonth is a Sunday, so Monday after
                    (dayOfWeek == DayOfWeek.MONDAY && dayOfMonth == 1 && current == 3)) {  // dayOfMonth is Saturday 1st, so Monday 3rd
                return candidate;
            }
            int count = 0;
            while (count++ < CronExpression.MAX_ATTEMPTS) {
                if (current == dayOfMonth) {
                    dayOfWeek = DayOfWeek.from(candidate);

                    if (dayOfWeek == DayOfWeek.SATURDAY) {
                        if (dayOfMonth != 1) {
                            candidate = candidate.minus(1, ChronoUnit.DAYS);
                        } else {
                            // exception for "1W" fields: execute on next Monday
                            candidate = candidate.plus(2, ChronoUnit.DAYS);
                        }
                    } else if (dayOfWeek == DayOfWeek.SUNDAY) {
                        candidate = candidate.plus(1, ChronoUnit.DAYS);
                    }
                    return atMidnight().adjustInto(candidate);
                } else {
                    candidate = Type.DAY_OF_MONTH.elapseUntil(cast(candidate), dayOfMonth);
                    current = Type.DAY_OF_MONTH.get(candidate);
                }
            }
            return null;
        };
    }

    private static boolean isWeekday(final DayOfWeek dayOfWeek) {
        return dayOfWeek != DayOfWeek.SATURDAY && dayOfWeek != DayOfWeek.SUNDAY;
    }

    /**
     * Returns a temporal adjuster that finds the last of the given day-of-week
     * in a month.
     */
    private static CronAdjuster lastInMonth(final DayOfWeek dayOfWeek) {
        final var adjuster = TemporalAdjusters.lastInMonth(dayOfWeek);
        return temporal -> {
            final var result = adjuster.adjustInto(temporal);
            return rollbackToMidnight(temporal, result);
        };
    }

    /**
     * Returns a temporal adjuster that finds {@code ordinal}-th occurrence of
     * the given day-of-week in a month.
     */
    private static CronAdjuster dayOfWeekInMonth(final int ordinal, final DayOfWeek dayOfWeek) {
        final var adjuster = TemporalAdjusters.dayOfWeekInMonth(ordinal, dayOfWeek);
        return temporal -> {
            var candidate = temporal;
            // TemporalAdjusters can overflow to a different month
            // in this case, attempt the same adjustment with the next/previous month
            for (int i = 0; i < 12; i++) {
                final var result = adjuster.adjustInto(candidate);
                if (result.get(ChronoField.MONTH_OF_YEAR) == candidate.get(ChronoField.MONTH_OF_YEAR)) {
                    return rollbackToMidnight(candidate, result);
                }
                candidate = result;
            }
            return null;
        };
    }

    /**
     * Rolls back the given {@code result} to midnight. When
     * {@code current} has the same day of month as {@code result}, the former
     * is returned, to make sure that we don't end up before where we started.
     */
    private static Temporal rollbackToMidnight(final Temporal current, final Temporal result) {
        if (result.get(ChronoField.DAY_OF_MONTH) == current.get(ChronoField.DAY_OF_MONTH)) {
            return current;
        } else {
            return atMidnight().adjustInto(result);
        }
    }


    /**
     * Functional divergence from upstream (see this file's header).
     *
     * <p>Spring attempts the roll-forward ONCE and does not re-check the result. For day-of-month
     * {@code L-n} expressions that single retry still lands before the seed — {@code
     * rollbackToMidnight} compares only {@code DAY_OF_MONTH}, not the whole date — and the loop in
     * {@link CronExpression#next} then converges on a fixed point: {@code next()} returns its
     * OWN argument and stops advancing ({@code L-28}, {@code L-30}, {@code L-40}).
     *
     * <p>What that costs downstream: {@code FiringPlanner.planSeries} assumes strict progress, so
     * it materializes the same occurrence up to the cap of 1,440 and returns {@code next_fire_at}
     * unchanged — the trigger stays due forever and the job re-executes on every tick. Measured:
     * 1,440 occurrences, 1 distinct.
     *
     * <p>Hence the roll-forward becomes a loop measured against the SEED, and exhaustion returns
     * {@code null}, which the chain already knows how to translate into "this expression never
     * fires" — a loud failure instead of a silent storm.
     */
    @Override
    public <T extends Temporal & Comparable<? super T>> @Nullable T nextOrSame(final T temporal) {
        var candidate = temporal;
        var result = adjust(candidate);
        for (int i = 0; i < CronExpression.MAX_ATTEMPTS && result != null && result.compareTo(temporal) < 0; i++) {
            // We ended up before the start, roll forward and try again
            // Both day-of-month and weekday adjusters search the next month.
            candidate = Type.DAY_OF_MONTH.rollForward(candidate);
            result = adjust(candidate);
            if (result != null) {
                result = type().reset(result);
            }
        }
        return (result != null && result.compareTo(temporal) < 0) ? null : result;
    }

    @SuppressWarnings("unchecked")
    private <T extends Temporal & Comparable<? super T>> @Nullable T adjust(final T temporal) {
        return (@Nullable T) this.adjuster.adjustInto(temporal);
    }


    @Override
    public boolean equals(final @Nullable Object other) {
        return (this == other || (other instanceof QuartzCronField that &&
                type() == that.type() && this.value.equals(that.value)));
    }

    @Override
    public int hashCode() {
        return this.value.hashCode();
    }

    @Override
    public String toString() {
        return type() + " '" + this.value + "'";
    }

}
