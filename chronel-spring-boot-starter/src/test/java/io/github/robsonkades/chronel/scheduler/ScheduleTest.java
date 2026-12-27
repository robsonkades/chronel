package io.github.robsonkades.chronel.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.robsonkades.chronel.cron.exception.InvalidCronExpressionException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;
import io.github.robsonkades.chronel.scheduler.internal.Schedules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Recurring schedules")
class ScheduleTest {
    @DisplayName("Keeps fixed-rate executions aligned with the original schedule at the interval boundary")
    @Test
    void fixedRateKeepsTheNominalAnchorUntilTheExactBoundary() {
        final var due = Instant.parse("2026-08-03T10:00:00.999999Z");
        final var period = Duration.ofMillis(2).plusNanos(1);
        final var rate = Schedule.fixedRate(period);
        assertThat(rate.next(due, due)).isEqualTo(due.plus(period));
        assertThat(rate.next(due, due.plus(period).minusNanos(1))).isEqualTo(due.plus(period));
        assertThat(rate.next(due, due.plus(period))).isEqualTo(due.plus(period).plus(period));
    }

    @DisplayName("Skips missed fixed-rate slots and measures fixed delays from completion")
    @Test
    void lateCompletionSkipsMissedSlotsButDelayStartsAtCompletion() {
        final var due = Instant.parse("2026-08-03T10:00:00Z");
        final var completed = due.plusSeconds(200);
        final var minute = Duration.ofMinutes(1);
        final var cron = Schedule.cron("0 * * * * *", ZoneOffset.UTC);
        final var rate = Schedule.fixedRate(minute);
        final var delay = Schedule.fixedDelay(minute);

        assertThat(cron.next(due, completed)).isEqualTo(due.plusSeconds(240));
        assertThat(rate.next(due, completed)).isEqualTo(due.plusSeconds(240));
        assertThat(delay.next(due, completed)).isEqualTo(due.plusSeconds(260));
        assertThat(rate.next(due, due.plusSeconds(60))).isEqualTo(due.plusSeconds(120));
    }

    @DisplayName("Computes the last day of the month in the configured time zone")
    @Test
    void lastDayOfMonthUsesLocalTimeInTheConfiguredZone() {
        final var due = Instant.parse("2028-02-01T00:00:00Z");
        final var cron = Schedule.cron("0 0 9 L * ?", ZoneId.of("America/Sao_Paulo"));
        assertThat(cron.next(due, due)).isEqualTo(Instant.parse("2028-02-29T12:00:00Z"));
    }

    @DisplayName("Preserves interval precision and the cron time zone across persistence")
    @Test
    void persistedSchedulesPreserveIntervalPrecisionAndCronZone() {
        final var due = Instant.parse("2028-02-01T00:00:00Z");
        final var completed = due.plusMillis(35);
        final var interval = Duration.ofMillis(7).plusNanos(42);
        assertThat(Schedules
                .decode(Schedules.encode(Schedule.fixedRate(interval)))
                .next(due, completed)).isEqualTo(due.plus(interval.multipliedBy(5)));
        assertThat(Schedules.decode(Schedules.encode(Schedule.fixedDelay(interval))).next(due, completed)).isEqualTo(
                completed.plus(interval));
        final var cron = Schedule.cron("0 0 9 L * ?", ZoneId.of("America/Sao_Paulo"));
        assertThat(Schedules.decode(Schedules.encode(cron)).next(due, completed)).isEqualTo(Instant.parse(
                "2028-02-29T12:00:00Z"));
    }

    @DisplayName("Rejects intervals shorter than one millisecond")
    @ParameterizedTest(name = "{0} ns")
    @ValueSource(longs = {-1, 0, 999_999})
    void intervalsMustBeAtLeastOneMillisecond(final long nanos) {
        final var interval = Duration.ofNanos(nanos);
        assertThatThrownBy(() -> Schedule.fixedRate(interval)).isInstanceOf(InvalidScheduleException.class);
        assertThatThrownBy(() -> Schedule.fixedDelay(interval)).isInstanceOf(InvalidScheduleException.class);
    }

    @DisplayName("Accepts intervals of exactly one millisecond")
    @Test
    void minimumIntervalIsAccepted() {
        final var due = Instant.parse("2026-08-03T10:00:00Z");
        final var interval = Duration.ofMillis(1);
        assertThat(Schedule.fixedRate(interval).next(due, due)).isEqualTo(due.plusMillis(1));
        assertThat(Schedule.fixedDelay(interval).next(due, due)).isEqualTo(due.plusMillis(1));
    }

    @DisplayName("Rejects invalid cron expressions during registration")
    @Test
    void invalidCronFailsAtRegistration() {
        assertThatThrownBy(() -> Schedule.cron("broken", ZoneOffset.UTC))
                .isInstanceOf(InvalidScheduleException.class)
                .hasCauseInstanceOf(InvalidCronExpressionException.class);
    }

    @DisplayName("Rejects impossible calendar dates when computing the next occurrence")
    @Test
    void impossibleDateDoesNotProduceARecurringExecution() {
        final var cron = Schedule.cron("0 0 9 31 FEB *", ZoneOffset.UTC);
        final var due = Instant.parse("2028-02-01T00:00:00Z");
        assertThatThrownBy(() -> cron.next(due, due))
                .isInstanceOf(InvalidScheduleException.class)
                .hasMessageContaining("No future match");
    }
}
