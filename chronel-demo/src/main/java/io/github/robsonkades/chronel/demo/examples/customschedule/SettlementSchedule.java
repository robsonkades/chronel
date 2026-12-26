package io.github.robsonkades.chronel.demo.examples.customschedule;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

import io.github.robsonkades.chronel.scheduler.Schedule;

/**
 * Schedules settlement at 09:00 on the next working day in the clearing bank's time zone.
 *
 * @param zone     time zone used for both the date and the settlement time
 * @param closures additional local dates when the bank is closed
 */
record SettlementSchedule(ZoneId zone, Set<LocalDate> closures) implements Schedule {
    /**
     * Starts with the local day after completion and skips weekends and bank closures.
     *
     * @param scheduled nominal execution time, unused for this completion-based rule
     * @param completed completion instant or initial registration time
     * @return the next eligible 09:00 settlement as an instant
     */
    @Override
    public Instant next(final Instant scheduled, final Instant completed) {
        var day = completed.atZone(zone).toLocalDate().plusDays(1);
        while (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY || closures.contains(day)) {
            day = day.plusDays(1);
        }
        return day.atTime(9, 0).atZone(zone).toInstant();
    }
}
