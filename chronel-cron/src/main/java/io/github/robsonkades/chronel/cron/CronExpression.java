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
 * Adapted from Spring Framework's org.springframework.scheduling.support.CronExpression
 * (https://github.com/spring-projects/spring-framework), under the same license. Changes: moved
 * to this package; dropped the org.springframework.util.Assert/StringUtils dependency
 * (Assert/StringUtils in this package cover the same calls) â€” org.jspecify.annotations.Nullable
 * is back, now that this project depends on JSpecify directly; the parser bounds expression length before tokenization; next() reanchors through LocalDateTime when the ZonedDateTime walk hits a fixed point in half-hour-offset zones (see reanchoredThroughWallClock).
 */
package io.github.robsonkades.chronel.cron;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.Temporal;
import java.util.Arrays;

import org.jspecify.annotations.Nullable;

import io.github.robsonkades.chronel.cron.exception.InvalidCronExpressionException;

/**
 * Representation of a
 * <a href="https://www.manpagez.com/man/5/crontab/">crontab expression</a>
 * that can calculate the next time it matches.
 *
 * <p>{@code CronExpression} instances are created through {@link #parse(String)};
 * the next match is determined with {@link #next(Temporal)}.
 *
 * <p>Supports a Quartz day-of-month/week field with an L/# expression. Follows
 * common cron conventions in every other respect, including 0-6 for SUN-SAT
 * (plus 7 for SUN as well). Note that Quartz deviates from the day-of-week
 * convention in cron through 1-7 for SUN-SAT whereas this strictly follows
 * cron even in combination with the optional Quartz-specific L/# expressions.
 */
public final class CronExpression {

    private static final int MAX_EXPRESSION_LENGTH = 4096;
    private static final int MAX_FIELD_ITEMS = 128;
    static final int MAX_ATTEMPTS = 366;

    private static final String[] MACROS = new String[]{
            "@yearly", "0 0 0 1 1 *",
            "@annually", "0 0 0 1 1 *",
            "@monthly", "0 0 0 1 * *",
            "@weekly", "0 0 0 * * 0",
            "@daily", "0 0 0 * * *",
            "@midnight", "0 0 0 * * *",
            "@hourly", "0 0 * * * *"
    };

    private final CronField[] fields;

    private final String expression;

    private CronExpression(
            final CronField seconds,
            final CronField minutes,
            final CronField hours,
            final CronField daysOfMonth,
            final CronField months,
            final CronField daysOfWeek,
            final String expression
    ) {

        // Reverse order, to make big changes first.
        // To make sure we end up at 0 nanos, we add an extra field.
        this.fields = new CronField[]{daysOfWeek, months, daysOfMonth, hours, minutes, seconds, BitsCronField.ZERO_NANOS};
        this.expression = expression;
    }


    /**
     * Parse the given
     * <a href="https://www.manpagez.com/man/5/crontab/">crontab expression</a>
     * string into a {@code CronExpression}.
     * The string has six single space-separated time and date fields:
     * <pre>
     * &#9484;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472; second (0-59)
     * &#9474; &#9484;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472; minute (0 - 59)
     * &#9474; &#9474; &#9484;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472; hour (0 - 23)
     * &#9474; &#9474; &#9474; &#9484;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472; day of the month (1 - 31)
     * &#9474; &#9474; &#9474; &#9474; &#9484;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472; month (1 - 12) (or JAN-DEC)
     * &#9474; &#9474; &#9474; &#9474; &#9474; &#9484;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472;&#9472; day of the week (0 - 7)
     * &#9474; &#9474; &#9474; &#9474; &#9474; &#9474;          (0 or 7 is Sunday, or MON-SUN)
     * &#9474; &#9474; &#9474; &#9474; &#9474; &#9474;
     * &#42; &#42; &#42; &#42; &#42; &#42;
     * </pre>
     *
     * <p>The following rules apply:
     * <ul>
     * <li>
     * A field may be an asterisk ({@code *}), which always stands for
     * "first-last". For the "day of the month" or "day of the week" fields, a
     * question mark ({@code ?}) may be used instead of an asterisk.
     * </li>
     * <li>
     * Ranges of numbers are expressed by two numbers separated with a hyphen
     * ({@code -}). The specified range is inclusive.
     * </li>
     * <li>Following a range (or {@code *}) with {@code /n} specifies
     * the interval of the number's value through the range.
     * </li>
     * <li>
     * English names can also be used for the "month" and "day of week" fields.
     * Use the first three letters of the particular day or month (case does not
     * matter).
     * </li>
     * <li>
     * The "day of month" and "day of week" fields can contain a
     * {@code L}-character, which stands for "last", and has a different meaning
     * in each field:
     * <ul>
     * <li>
     * In the "day of month" field, {@code L} stands for "the last day of the
     * month". If followed by a negative offset (i.e. {@code L-n}), it means
     * "{@code n}th-to-last day of the month". If followed by {@code W} (i.e.
     * {@code LW}), it means "the last weekday of the month".
     * </li>
     * <li>
     * In the "day of week" field, {@code dL} or {@code DDDL} stands for
     * "the last day of week {@code d} (or {@code DDD}) in the month".
     * </li>
     * </ul>
     * </li>
     * <li>
     * The "day of month" field can be {@code nW}, which stands for "the nearest
     * weekday to day of the month {@code n}".
     * If {@code n} falls on Saturday, this yields the Friday before it.
     * If {@code n} falls on Sunday, this yields the Monday after,
     * which also happens if {@code n} is {@code 1} and falls on a Saturday
     * (i.e. {@code 1W} stands for "the first weekday of the month").
     * </li>
     * <li>
     * The "day of week" field can be {@code d#n} (or {@code DDD#n}), which
     * stands for "the {@code n}-th day of week {@code d} (or {@code DDD}) in
     * the month".
     * </li>
     * </ul>
     *
     * <p>Example expressions:
     * <ul>
     * <li>{@code "0 0 * * * *"} = the top of every hour of every day</li>
     * <li><code>"*&#47;10 * * * * *"</code> = every ten seconds</li>
     * <li>{@code "0 0 8-10 * * *"} = 8, 9 and 10 o'clock of every day</li>
     * <li>{@code "0 0 6,19 * * *"} = 6:00 AM and 7:00 PM every day</li>
     * <li>{@code "0 0/30 8-10 * * *"} = 8:00, 8:30, 9:00, 9:30, 10:00 and 10:30 every day</li>
     * <li>{@code "0 0 9-17 * * MON-FRI"} = on the hour nine-to-five weekdays</li>
     * <li>{@code "0 0 0 25 12 ?"} = every Christmas Day at midnight</li>
     * <li>{@code "0 0 0 L * *"} = last day of the month at midnight</li>
     * <li>{@code "0 0 0 L-3 * *"} = third-to-last day of the month at midnight</li>
     * <li>{@code "0 0 0 1W * *"} = first weekday of the month at midnight</li>
     * <li>{@code "0 0 0 LW * *"} = last weekday of the month at midnight</li>
     * <li>{@code "0 0 0 * * 5L"} = last Friday of the month at midnight</li>
     * <li>{@code "0 0 0 * * THUL"} = last Thursday of the month at midnight</li>
     * <li>{@code "0 0 0 ? * 5#2"} = the second Friday in the month at midnight</li>
     * <li>{@code "0 0 0 ? * MON#1"} = the first Monday in the month at midnight</li>
     * </ul>
     *
     * <p>The following macros are also supported.
     * <ul>
     * <li>{@code "@yearly"} (or {@code "@annually"}) to run once a year, i.e. {@code "0 0 0 1 1 *"}</li>
     * <li>{@code "@monthly"} to run once a month, i.e. {@code "0 0 0 1 * *"}</li>
     * <li>{@code "@weekly"} to run once a week, i.e. {@code "0 0 0 * * 0"}</li>
     * <li>{@code "@daily"} (or {@code "@midnight"}) to run once a day, i.e. {@code "0 0 0 * * *"}</li>
     * <li>{@code "@hourly"} to run once an hour, i.e. {@code "0 0 * * * *"}</li>
     * </ul>
     *
     * @param expression the expression string to parse, up to 4096 UTF-16 code units
     * and 128 comma-separated items per field
     * @return the parsed {@code CronExpression} object
     * @throws InvalidCronExpressionException if the expression is malformed or exceeds the parser limits
     */
    public static CronExpression parse(final String expression) {
        Assert.hasLength(expression, "Expression must not be empty");
        if (expression.length() > MAX_EXPRESSION_LENGTH) {
            throw new InvalidCronExpressionException("Cron expression exceeds " + MAX_EXPRESSION_LENGTH + " characters");
        }

        final var resolved = resolveMacros(expression);
        final var fields = StringUtils.splitFields(resolved);
        if (fields.length != 6) {
            throw new InvalidCronExpressionException(String.format(
                    "Cron expression must consist of 6 fields (found %d in \"%s\")", fields.length, resolved));
        }
        for (final var field : fields) {
            int items = 1;
            for (int index = 0; index < field.length(); index++) {
                if (field.charAt(index) == ',' && ++items > MAX_FIELD_ITEMS) {
                    throw new InvalidCronExpressionException("Cron field exceeds " + MAX_FIELD_ITEMS + " items");
                }
            }
        }
        try {
            final var seconds = CronField.parseSeconds(fields[0]);
            final var minutes = CronField.parseMinutes(fields[1]);
            final var hours = CronField.parseHours(fields[2]);
            final var daysOfMonth = CronField.parseDaysOfMonth(fields[3]);
            final var months = CronField.parseMonth(fields[4]);
            final var daysOfWeek = CronField.parseDaysOfWeek(fields[5]);

            return new CronExpression(seconds, minutes, hours, daysOfMonth, months, daysOfWeek, resolved);
        } catch (final IllegalArgumentException ex) {
            final var msg = ex.getMessage() + " in cron expression \"" + resolved + "\"";
            throw new InvalidCronExpressionException(msg, ex);
        }
    }

    /**
     * Determine whether the given string represents a valid cron expression.
     *
     * @param expression the expression to evaluate
     * @return {@code true} if the given expression is a valid cron expression
     */
    public static boolean isValidExpression(final @Nullable String expression) {
        if (expression == null) {
            return false;
        }
        try {
            parse(expression);
            return true;
        } catch (final InvalidCronExpressionException ex) {
            return false;
        }
    }


    private static String resolveMacros(final String expression) {
        final var trimmed = expression.trim();
        for (int i = 0; i < MACROS.length; i = i + 2) {
            if (MACROS[i].equalsIgnoreCase(trimmed)) {
                return MACROS[i + 1];
            }
        }
        return trimmed;
    }


    /**
     * Finds the first match strictly after the seed. Use {@link LocalDateTime}
     * for a local calendar or {@link ZonedDateTime} to account for zone transitions.
     *
     * @param temporal the seed value
     * @param <T>      the type of temporal
     * @return the next temporal that matches this expression, or {@code null}
     * if no such temporal can be found
     */
    public <T extends Temporal & Comparable<? super T>> @Nullable T next(final T temporal) {
        final var result = nextOrSame(ChronoUnit.NANOS.addTo(temporal, 1));
        if (result != null && result.compareTo(temporal) <= 0 && temporal instanceof ZonedDateTime zoned) {
            return reanchoredThroughWallClock(zoned, temporal);
        }
        return result;
    }

    /**
     * Reanchors a stalled zoned search using local calendar fields.
     *
     * <p>Field arithmetic over {@link ZonedDateTime} has a fixed point in HALF-hour offset zones:
     * each {@code with()}/{@code truncatedTo()} in the {@code CronField}s re-resolves the offset,
     * and in {@code Australia/Lord_Howe} and {@code Pacific/Chatham} the search lands back on the
     * seed itself. Measured: {@code "0 0 1 * * *"} starting from
     * {@code 2026-04-05T01:00+11:00[Australia/Lord_Howe]} returns exactly that instant, and it
     * repeats at every transition from 2024 to 2030. Note that 01:00 there is NOT ambiguous â€” the
     * overlap is 01:30-02:00 â€” so this is arithmetic, not DST semantics.
     *
     * <p>Downstream the effect is permanent rather than transient: the progress guard in
     * {@code NextFireCalculator} throws, {@code FiringPlanner} propagates before assembling the
     * plan, {@code next_fire_at} is never rewritten, and the next tick repeats with the SAME seed â€”
     * so a daily job never fires again while the node stays healthy. A guard that turns silent
     * corruption into a loud failure is right; a loud failure with no recovery path only trades one
     * defect for another.
     *
     * <p>The {@link LocalDateTime} path has no such fixed point, because wall-clock arithmetic
     * re-resolves nothing, so the walk is re-anchored there and the zone reattached afterward. A
     * naive retry would not do: a second pass converges on the same fixed point.
     */
    private <T extends Temporal & Comparable<? super T>> @Nullable T reanchoredThroughWallClock(final ZonedDateTime zoned, final T seed) {
        final var local = nextOrSame(zoned.toLocalDateTime().plusNanos(1));
        if (local == null) {
            return null;
        }
        @SuppressWarnings("unchecked")
        final var reanchored = (T) local.atZone(zoned.getZone());
        return reanchored.compareTo(seed) > 0 ? reanchored : null;
    }


    private <T extends Temporal & Comparable<? super T>> @Nullable T nextOrSame(final T temporal) {
        var candidate = temporal;
        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            final var result = nextOrSameInternal(candidate);
            if (result == null || result.equals(candidate)) {
                return result;
            }
            candidate = result;
        }
        return null;
    }

    private <T extends Temporal & Comparable<? super T>> @Nullable T nextOrSameInternal(final T temporal) {
        var candidate = temporal;
        for (final var field : this.fields) {
            final var next = field.nextOrSame(candidate);
            if (next == null) {
                return null;
            }
            candidate = next;
        }
        return candidate;
    }


    @Override
    public boolean equals(final @Nullable Object other) {
        return (this == other || (other instanceof CronExpression that &&
                Arrays.equals(this.fields, that.fields)));
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(this.fields);
    }

    /**
     * Return the expression string used to create this {@code CronExpression}.
     */
    @Override
    public String toString() {
        return this.expression;
    }

}
