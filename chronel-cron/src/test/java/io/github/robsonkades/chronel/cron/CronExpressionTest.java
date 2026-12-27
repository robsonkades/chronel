/*
 * Copyright 2026 The Chronel Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.robsonkades.chronel.cron;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.robsonkades.chronel.cron.exception.InvalidCronExpressionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifies the adaptation (Assert/StringUtils rewritten, the rest copied from Spring) against
 * known cases — including the Quartz L/W/# extensions, since those are exactly the kind of edge an
 * adaptation gets wrong by accident.
 */
@DisplayName("Cron execution times")
class CronExpressionTest {
    @DisplayName("Rejects oversized expressions before splitting them into fields")
    @Test
    void boundsInputBeforeTokenizingIt() {
        final var normal = "0 0 0 * * *";
        final var exact = normal + " ".repeat(4096 - normal.length());
        assertThat(CronExpression.isValidExpression(exact)).isTrue();
        assertThat(CronExpression.isValidExpression(exact + " ")).isFalse();
        assertThatThrownBy(() -> CronExpression.parse(exact + " "))
                .isInstanceOf(InvalidCronExpressionException.class)
                .hasMessageNotContaining(normal);
    }

    @DisplayName("Limits list lengths in standard and Quartz fields")
    @Test
    void boundsListsBeforeBuildingOrdinaryAndQuartzFields() {
        final var seconds = "0,".repeat(127) + "0 0 0 * * *";
        final var quartz = "1W,".repeat(127) + "1W * *";
        assertThat(CronExpression.isValidExpression(seconds)).isTrue();
        assertThat(CronExpression.isValidExpression("0," + seconds)).isFalse();
        assertThat(CronExpression.isValidExpression("0 0 0 " + quartz)).isTrue();
        assertThat(CronExpression.isValidExpression("0 0 0 1W," + quartz)).isFalse();
    }

    @DisplayName("Keeps the valid hour before the daylight saving gap in Chatham")
    @Test
    void validHourBeforeAQuarterHourGapIsNotSkipped() {
        final var zone = ZoneId.of("Pacific/Chatham");
        final var seed = ZonedDateTime.of(2026, 9, 27, 0, 45, 0, 0, zone);
        final var cron = CronExpression.parse("0 0 2 * * *");
        assertThat(cron.next(seed)).isEqualTo(ZonedDateTime.of(2026, 9, 27, 2, 0, 0, 0, zone));
        assertThat(CronExpression.parse("0 45 3 * * *").next(seed)).isEqualTo(ZonedDateTime.of(
                2026,
                9,
                27,
                3,
                45,
                0,
                0,
                zone
        ));
    }

    @DisplayName("Skips missing hours and fires twice when an hour repeats")
    @Test
    void skipsTheMissingHourAndKeepsBothOccurrencesOfAnOverlappingHour() {
        final var zone = ZoneId.of("America/New_York");
        final var spring = ZonedDateTime.of(2026, 3, 8, 0, 40, 0, 0, zone);
        assertThat(CronExpression.parse("0 30 2 * * *").next(spring)).isEqualTo(ZonedDateTime.of(
                2026,
                3,
                9,
                2,
                30,
                0,
                0,
                zone
        ));
        final var fall = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, zone);
        assertThat(CronExpression
                .parse("0 30 1 * * *")
                .next(fall.withEarlierOffsetAtOverlap())).isEqualTo(fall.withLaterOffsetAtOverlap());
    }

    @DisplayName("Preserves unambiguous local times across daylight saving transitions")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"Australia/Lord_Howe", "Pacific/Chatham", "Europe/London", "America/New_York", "America/Santiago", "Africa/Cairo"})
    void dailySchedulesKeepUnambiguousLocalTimesAroundTransitions(final String zoneName) {
        final var zone = ZoneId.of(zoneName);
        final var rules = zone.getRules();
        var transition = rules.nextTransition(Instant.parse("2026-01-01T00:00:00Z"));
        var checked = 0;
        while (transition != null && transition.getDateTimeBefore().getYear() == 2026) {
            for (int minute = 0; minute < 24 * 60; minute += 15) {
                final var cron = CronExpression.parse("0 %d %d * * *".formatted(minute % 60, minute / 60));
                for (int delta = -150; delta <= 120; delta += 5) {
                    final var seed = transition.getInstant().plusSeconds(delta * 60L).atZone(zone);
                    var local = seed.toLocalDate().atTime(minute / 60, minute % 60);
                    if (!local.isAfter(seed.toLocalDateTime())) {
                        local = local.plusDays(1);
                    }
                    // Only compare with the simple local-calendar rule when it has a unique answer.
                    if (rules.getValidOffsets(seed.toLocalDateTime()).size() == 1 && rules
                            .getValidOffsets(local)
                            .size() == 1 && rules
                            .getValidOffsets(local.minusDays(1))
                            .size() <= 1) {
                        checked++;
                        assertThat(cron.next(seed)).as("%s after %s", cron, seed).isEqualTo(local.atZone(zone));
                    }
                }
            }
            transition = rules.nextTransition(transition.getInstant());
        }
        assertThat(checked).as("calendar checks in %s", zoneName).isPositive();
    }

    @DisplayName("Prevents integer overflow when the step exceeds the remaining range")
    @Test
    void incrementLargerThanIntegerRangeRemainderDoesNotWrap() {
        final var cron = CronExpression.parse("1/2147483647 * * * * *");
        final var seed = ZonedDateTime.of(2026, 8, 13, 10, 0, 1, 0, ZoneOffset.UTC);

        assertThat(cron.next(seed)).isEqualTo(seed.plusMinutes(1));
    }

    @DisplayName("Fires every ten seconds")
    @Test
    void everyTenSeconds() {
        final var cron = CronExpression.parse("*/10 * * * * *");
        final var seed = ZonedDateTime.of(2026, 8, 13, 10, 0, 3, 0, ZoneOffset.UTC);

        assertThat(cron.next(seed)).isEqualTo(ZonedDateTime.of(2026, 8, 13, 10, 0, 10, 0, ZoneOffset.UTC));
    }

    @DisplayName("Selects the next 2 AM strictly after the starting time")
    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({"2026-08-13T01:00Z, 2026-08-13T02:00Z", "2026-08-13T02:00Z, 2026-08-14T02:00Z", "2026-08-13T03:00Z, 2026-08-14T02:00Z"})
    void dailyAtTwoIsStrictlyAfterTheSeed(final ZonedDateTime seed, final ZonedDateTime expected) {
        final var cron = CronExpression.parse("0 0 2 * * *");
        assertThat(cron.next(seed)).isEqualTo(expected);
    }

    @DisplayName("Skips weekends for weekday schedules")
    @Test
    void weekdayRangeSkipsWeekend() {
        final var cron = CronExpression.parse("0 0 9 * * MON-FRI");
        // 2026-08-14 is a Friday; after 9am on Friday, the next one is Monday 2026-08-17
        final var seed = ZonedDateTime.of(2026, 8, 14, 10, 0, 0, 0, ZoneOffset.UTC);

        assertThat(cron.next(seed)).isEqualTo(ZonedDateTime.of(2026, 8, 17, 9, 0, 0, 0, ZoneOffset.UTC));
    }

    @DisplayName("Expands the daily macro to the midnight schedule")
    @Test
    void dailyMacroMatchesExplicitExpression() {
        final var macro = CronExpression.parse("@daily");
        final var explicit = CronExpression.parse("0 0 0 * * *");
        final var seed = ZonedDateTime.of(2026, 8, 13, 1, 0, 0, 0, ZoneOffset.UTC);

        assertThat(macro.next(seed)).isEqualTo(explicit.next(seed));
        assertThat(macro.next(seed)).isEqualTo(ZonedDateTime.of(2026, 8, 14, 0, 0, 0, 0, ZoneOffset.UTC));
    }

    @DisplayName("Finds the midnight that matches each monthly rule")
    @ParameterizedTest(name = "{0} starting at {1} → {2}")
    @CsvSource({"0 0 0 L * *,    2026-08-01, 2026-08-31", "0 0 0 L * *,    2028-02-01, 2028-02-29", "0 0 0 L-3 * *,  2026-08-01, 2026-08-28", "0 0 0 1W * *,   2026-07-25, 2026-08-03", "0 0 0 1W * *,   2026-10-25, 2026-11-02", "0 0 0 LW * *,   2026-08-01, 2026-08-31", "0 0 0 LW * *,   2026-05-01, 2026-05-29", "0 0 0 LW * *,   2026-10-01, 2026-10-30", "0 0 0 * * 5L,   2026-08-01, 2026-08-28", "0 0 0 ? * 5#2,  2026-09-01, 2026-09-11"})
    void monthlyRulesSelectTheExpectedMidnight(
            final String expression,
            final LocalDate from,
            final LocalDate expected
    ) {
        final var cron = CronExpression.parse(expression);
        assertThat(cron.next(from.atStartOfDay(ZoneOffset.UTC))).isEqualTo(expected.atStartOfDay(ZoneOffset.UTC));
    }

    @DisplayName("Returns null when the schedule requires a sixth Friday in a month")
    @Test
    void returnsNullWhenNoMonthHasASixthFriday() {
        final var cron = CronExpression.parse("0 0 0 ? * 5#6");
        final var seed = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

        assertThat(cron.next(seed)).isNull();
    }

    @DisplayName("Preserves the time zone of the starting time")
    @Test
    void preservesTheZoneOfTheSeed() {
        final var cron = CronExpression.parse("0 30 14 * * *");
        final var seed = ZonedDateTime.of(2026, 8, 13, 10, 0, 0, 0, ZoneId.of("America/Sao_Paulo"));

        final var next = cron.next(seed);

        assertThat(next).isNotNull();
        assertThat(next.getZone()).isEqualTo(ZoneId.of("America/Sao_Paulo"));
        assertThat(next).isEqualTo(ZonedDateTime.parse("2026-08-13T14:30-03:00[America/Sao_Paulo]"));
    }

    @DisplayName("Rejects expressions with the wrong number of fields")
    @Test
    void rejectsWrongFieldCount() {
        assertThatThrownBy(() -> CronExpression.parse("0 0"))
                .isInstanceOf(InvalidCronExpressionException.class)
                .hasMessageContaining("6 fields");
    }

    @DisplayName("Rejects invalid field values and increments")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"", "not a cron expression at all", "60 * * * * *", "0 0 24 * * *", "*/0 * * * * *", "0 0 0 ? * 5#0", "0 0 0 32W * *"})
    void rejectsInvalidFields(final String expression) {
        assertThatThrownBy(() -> CronExpression.parse(expression)).isInstanceOf(InvalidCronExpressionException.class);
        assertThat(CronExpression.isValidExpression(expression)).isFalse();
    }

    @DisplayName("Distinguishes valid expressions from invalid ones")
    @Test
    void isValidExpressionReportsCorrectly() {
        assertThat(CronExpression.isValidExpression("0 0 2 * * *")).isTrue();
        assertThat(CronExpression.isValidExpression("garbage")).isFalse();
        assertThat(CronExpression.isValidExpression(null)).isFalse();
    }

    /**
     * A day-of-week range of width zero on Sunday — {@code 7-7}, or {@code SUN-SUN} once the ordinals
     * are replaced — is Sunday, not every day. The rewrite that makes a WRAPPING {@code 7-1} mean
     * Sunday-to-Monday used to fire for it too, and "weekly on Sunday" ran seven times a week.
     */
    @DisplayName("Fires only on Sundays for a Sunday-to-Sunday range")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"0 0 3 * * 7-7", "0 0 3 * * SUN-SUN"})
    void aSundayOnlyRangeFiresOnSundaysOnly(final String expression) {
        final var cron = CronExpression.parse(expression);
        final var monday = ZonedDateTime.of(2026, 1, 5, 0, 0, 0, 0, ZoneOffset.UTC);

        final var first = cron.next(monday);

        assertThat(first).isNotNull();
        assertThat(first.getDayOfWeek()).isEqualTo(DayOfWeek.SUNDAY);
        assertThat(cron.next(first)).isEqualTo(first.plusDays(7));
    }

    /**
     * The counterpart the fix must preserve: a wrapping range that starts on Sunday still means Sunday and Monday.
     */
    @DisplayName("Includes both days in a Sunday-to-Monday range")
    @Test
    void aWrappingSundayRangeStillMeansSundayAndMonday() {
        final var cron = CronExpression.parse("0 0 3 * * 7-1");
        final var monday = ZonedDateTime.of(2026, 1, 5, 0, 0, 0, 0, ZoneOffset.UTC);

        final var first = cron.next(monday);
        assertThat(first).isNotNull();
        final var second = cron.next(first);
        assertThat(second).isNotNull();
        final var third = cron.next(second);
        assertThat(third).isNotNull();

        assertThat(first.getDayOfWeek()).isEqualTo(DayOfWeek.MONDAY);
        assertThat(second.getDayOfWeek()).isEqualTo(DayOfWeek.SUNDAY);
        assertThat(third.getDayOfWeek()).isEqualTo(DayOfWeek.MONDAY);
    }

    @DisplayName("Always returns a time strictly after the starting time")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"*/10 * * * * *", "0 0 2 * * *", "0 0 0 L * *", "0 0 0 L-3 * *", "0 0 0 L-28 * *", "0 0 0 L-30 * *", "0 0 0 LW * *", "0 0 0 1W * *", "0 0 0 * * 5L", "0 0 0 ? * 5#2", "0 0 0 29 2 *"})
    void nextIsAlwaysStrictlyAfterTheSeed(final String expression) {
        final var cron = CronExpression.parse(expression);
        var seed = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

        for (int i = 0; i < 200; i++) {
            final var next = cron.next(seed);
            assertThat(next).as("iteration %d of '%s' from %s", i, expression, seed).isNotNull().isAfter(seed);
            seed = next;
        }
    }
}
