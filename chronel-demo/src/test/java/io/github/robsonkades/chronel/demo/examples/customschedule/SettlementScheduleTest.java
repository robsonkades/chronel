package io.github.robsonkades.chronel.demo.examples.customschedule;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Custom settlement schedule")
class SettlementScheduleTest {
    @DisplayName("Skips a Friday bank closure and the weekend, then runs at 9 AM in São Paulo")
    @Test
    void nextWorkingDayAfterNewYear() {
        final var zone = ZoneId.of("America/Sao_Paulo");
        final var schedule = new SettlementSchedule(zone, Set.of(LocalDate.of(2027, 1, 1)));
        final var completed = Instant.parse("2027-01-01T01:00:00Z"); // December 31 locally

        assertThat(schedule.next(completed, completed)).isEqualTo(Instant.parse("2027-01-04T12:00:00Z"));
    }
}
