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
 * Adapted from Spring Framework's org.springframework.scheduling.support.BitsCronField
 * (https://github.com/spring-projects/spring-framework), under the same license. Changes: moved
 * to this package; dropped the org.springframework.util.Assert/StringUtils dependency
 * (Assert/StringUtils in this package cover the same calls) — org.jspecify.annotations.Nullable
 * is back, now that this project depends on JSpecify directly. ONE functional divergence: a
 * day-of-week range of width zero written as "7-7" (or "SUN-SUN") is Sunday, not every day —
 * upstream's rewrite of a leading 7 to 0 fires for it too and expands the range to 0..7 (see
 * parseRange).
 */
package io.github.robsonkades.chronel.cron;

import java.time.DateTimeException;
import java.time.temporal.Temporal;
import java.time.temporal.ValueRange;

import org.jspecify.annotations.Nullable;

/**
 * Efficient bitwise-operator extension of {@link CronField}.
 * Created using the {@code parse*} methods.
 */
final class BitsCronField extends CronField {

    public static final BitsCronField ZERO_NANOS = forZeroNanos();

    private static final long MASK = 0xFFFFFFFFFFFFFFFFL;

    // we store at most 60 bits, for seconds and minutes, so a 64-bit long suffices
    private long bits;


    private BitsCronField(final Type type) {
        super(type);
    }


    /**
     * Return a {@code BitsCronField} enabled for 0 nanoseconds.
     */
    private static BitsCronField forZeroNanos() {
        final var field = new BitsCronField(Type.NANO);
        field.setBit(0);
        return field;
    }

    /**
     * Parse the given value into a seconds {@code BitsCronField}, the first entry of a cron expression.
     */
    public static BitsCronField parseSeconds(final String value) {
        return parseField(value, Type.SECOND);
    }

    /**
     * Parse the given value into a minutes {@code BitsCronField}, the second entry of a cron expression.
     */
    public static BitsCronField parseMinutes(final String value) {
        return BitsCronField.parseField(value, Type.MINUTE);
    }

    /**
     * Parse the given value into an hours {@code BitsCronField}, the third entry of a cron expression.
     */
    public static BitsCronField parseHours(final String value) {
        return BitsCronField.parseField(value, Type.HOUR);
    }

    /**
     * Parse the given value into a days of months {@code BitsCronField}, the fourth entry of a cron expression.
     */
    public static BitsCronField parseDaysOfMonth(final String value) {
        return parseDate(value, Type.DAY_OF_MONTH);
    }

    /**
     * Parse the given value into a month {@code BitsCronField}, the fifth entry of a cron expression.
     */
    public static BitsCronField parseMonth(final String value) {
        return BitsCronField.parseField(value, Type.MONTH);
    }

    /**
     * Parse the given value into a days of week {@code BitsCronField}, the sixth entry of a cron expression.
     */
    public static BitsCronField parseDaysOfWeek(final String value) {
        final var result = parseDate(value, Type.DAY_OF_WEEK);
        if ((result.bits & 1L) != 0) {
            // cron supports 0 for Sunday; we use 7 like java.time
            result.setBit(7);
            result.bits &= ~1L;
        }
        return result;
    }

    private static BitsCronField parseDate(final String value, final BitsCronField.Type type) {
        return BitsCronField.parseField(value.equals("?") ? "*" : value, type);
    }

    private static BitsCronField parseField(final String value, final Type type) {
        Assert.hasLength(value, "Value must not be empty");
        try {
            final var result = new BitsCronField(type);
            final var fields = StringUtils.splitList(value);
            for (final var field : fields) {
                final var slashPos = field.indexOf('/');
                if (slashPos == -1) {
                    final var range = parseRange(field, type);
                    result.setBits(range);
                } else {
                    final var rangeStr = field.substring(0, slashPos);
                    final var deltaStr = field.substring(slashPos + 1);
                    ValueRange range = parseRange(rangeStr, type);
                    if (rangeStr.indexOf('-') == -1) {
                        range = ValueRange.of(range.getMinimum(), type.range().getMaximum());
                    }
                    final var delta = Integer.parseInt(deltaStr);
                    if (delta <= 0) {
                        throw new IllegalArgumentException("Incrementer delta must be 1 or higher");
                    }
                    result.setBits(range, delta);
                }
            }
            return result;
        } catch (final DateTimeException | IllegalArgumentException ex) {
            final var msg = ex.getMessage() + " '" + value + "'";
            throw new IllegalArgumentException(msg, ex);
        }
    }

    private static ValueRange parseRange(final String value, final Type type) {
        if (value.equals("*")) {
            return type.range();
        } else {
            final var hyphenPos = value.indexOf('-');
            if (hyphenPos == -1) {
                final var result = type.checkValidValue(Integer.parseInt(value));
                return ValueRange.of(result, result);
            } else {
                int min = Integer.parseInt(value, 0, hyphenPos, 10);
                int max = Integer.parseInt(value, hyphenPos + 1, value.length(), 10);
                min = type.checkValidValue(min);
                max = type.checkValidValue(max);
                // If used as a minimum in a WRAPPING range, Sunday means 0 (not 7): "7-1" is Sunday to
                // Monday. Upstream applied the rewrite to "7-7" as well, turning a range of width zero
                // into 0..7 — every day of the week for an expression that says Sunday (the divergence
                // this file's header records)
                if (type == Type.DAY_OF_WEEK && min == 7 && max != 7) {
                    min = 0;
                }
                return ValueRange.of(min, max);
            }
        }
    }


    @Override
    public <T extends Temporal & Comparable<? super T>> @Nullable T nextOrSame(final T temporal) {
        var candidate = temporal;
        int current = type().get(candidate);
        int next = nextSetBit(current);
        if (next == -1) {
            candidate = type().rollForward(candidate);
            next = nextSetBit(type().get(candidate));
            if (next == -1) {
                candidate = type().rollForward(candidate);
                next = nextSetBit(0);
            }
        }
        if (next == current) {
            return candidate;
        } else {
            int count = 0;
            current = type().get(candidate);
            while (current != next && count++ < CronExpression.MAX_ATTEMPTS) {
                candidate = type().elapseUntil(candidate, next);
                current = type().get(candidate);
                next = nextSetBit(current);
                if (next == -1) {
                    candidate = type().rollForward(candidate);
                    next = nextSetBit(type().get(candidate));
                    if (next == -1) {
                        candidate = type().rollForward(candidate);
                        next = nextSetBit(0);
                    }
                    current = type().get(candidate);
                }
            }
            if (count >= CronExpression.MAX_ATTEMPTS) {
                return null;
            }
            return type().reset(candidate);
        }
    }

    private int nextSetBit(final int fromIndex) {
        final var result = this.bits & (MASK << fromIndex);
        if (result != 0) {
            return Long.numberOfTrailingZeros(result);
        } else {
            return -1;
        }
    }

    private void setBits(final ValueRange range) {
        if (range.getMinimum() == range.getMaximum()) {
            setBit((int) range.getMinimum());
        } else {
            final var minMask = MASK << range.getMinimum();
            final var maxMask = MASK >>> -(range.getMaximum() + 1);
            this.bits |= (minMask & maxMask);
        }
    }

    private void setBits(final ValueRange range, final int delta) {
        if (delta == 1) {
            setBits(range);
        } else {
            for (long i = range.getMinimum(); i <= range.getMaximum(); i += delta) {
                setBit((int) i);
            }
        }
    }

    private void setBit(final int index) {
        this.bits |= (1L << index);
    }


    @Override
    public boolean equals(final @Nullable Object other) {
        return (this == other || (other instanceof BitsCronField that &&
                type() == that.type() && this.bits == that.bits));
    }

    @Override
    public int hashCode() {
        return Long.hashCode(this.bits);
    }

    @Override
    public String toString() {
        final var builder = new StringBuilder(type().toString());
        builder.append(" {");
        int i = nextSetBit(0);
        if (i != -1) {
            builder.append(i);
            i = nextSetBit(i + 1);
            while (i != -1) {
                builder.append(", ");
                builder.append(i);
                i = nextSetBit(i + 1);
            }
        }
        builder.append('}');
        return builder.toString();
    }

}
