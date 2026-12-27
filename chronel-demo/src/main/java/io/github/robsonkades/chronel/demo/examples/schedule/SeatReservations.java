package io.github.robsonkades.chronel.demo.examples.schedule;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.ChronelTask;

/**
 * Creates a seat hold and its future expiration in the same transaction.
 */
@Service
class SeatReservations {
    /**
     * Provides the information required to confirm a temporary reservation.
     *
     * @param id        unique hold ID, also used as the expiration task ID
     * @param seat      reserved seat
     * @param expiresAt confirmation deadline
     */
    record Hold(UUID id, String seat, Instant expiresAt) {
    }

    /**
     * Identifies one specific hold even when a seat is booked again.
     *
     * @param id original hold ID
     */
    record ExpireHold(UUID id) {
    }

    private final JdbcClient database;
    private final ChronelScheduler scheduler;

    /**
     * Uses a shared database transaction for the reservation and the pending task.
     *
     * @param database  client for seat updates
     * @param scheduler Chronel submission API
     */
    SeatReservations(final JdbcClient database, final ChronelScheduler scheduler) {
        this.database = database;
        this.scheduler = scheduler;
    }

    /**
     * Claims an available seat and schedules its release 30 seconds later.
     *
     * @param seat requested seat name
     * @return the new hold, or an empty result when the seat is unavailable
     */
    @Transactional
    public Optional<Hold> hold(final String seat) {
        final var hold = new Hold(UUID.randomUUID(), seat, Instant.now().plusSeconds(30));
        final var reserved = database.sql("""
                update demo_seat set hold_id = ?, expires_at = ?
                where seat = ? and hold_id is null
                """).params(hold.id().toString(), hold.expiresAt().atOffset(ZoneOffset.UTC), seat).update();
        if (reserved == 0) {
            return Optional.empty();
        }
        scheduler.schedule(new ExpireHold(hold.id()), hold.id().toString(), hold.expiresAt());
        return Optional.of(hold);
    }

    /**
     * Confirms the hold only before its deadline.
     *
     * @param id hold ID
     * @return whether this operation confirmed the hold
     */
    boolean confirm(final UUID id) {
        return database.sql("""
                update demo_seat set confirmed = ?, expires_at = null
                where hold_id = ? and expires_at > ?
                """).params(true, id.toString(), OffsetDateTime.now(ZoneOffset.UTC)).update() == 1;
    }

    /**
     * Releases only the matching unconfirmed hold, so a late execution cannot cancel a later reservation.
     *
     * @param hold original hold to expire
     */
    @ChronelTask("expire-hold")
    public void expire(final ExpireHold hold) {
        // A late or repeated task must never release a confirmed seat or a newer hold.
        database.sql("""
                update demo_seat set hold_id = null, expires_at = null
                where hold_id = ? and confirmed = ?
                """).params(hold.id().toString(), false).update();
    }
}
