package io.github.robsonkades.chronel.demo.examples.schedule;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Lets a caller hold a seat, confirm the hold and watch unconfirmed seats return to availability.
 */
@RestController
class SeatController {
    private final SeatReservations reservations;
    private final JdbcClient database;

    /**
     * Uses the reservation service for changes and the seat table for availability.
     *
     * @param reservations operations on individual holds
     * @param database     client for listing seats
     */
    SeatController(final SeatReservations reservations, final JdbcClient database) {
        this.reservations = reservations;
        this.database = database;
    }

    /**
     * Lists seats with no active hold or confirmed booking.
     *
     * @return available seat names in ascending order
     */
    @GetMapping("/seats")
    List<String> available() {
        final var seats = database.sql("select seat from demo_seat where hold_id is null order by seat").query(String.class).list();
        return List.copyOf(seats);
    }

    /**
     * Reserves one available seat and schedules its expiration.
     *
     * @param seat seat name such as {@code A1}
     * @return HTTP 201 with the confirmation ID and deadline
     * @throws ResponseStatusException with HTTP 409 if the seat is unknown or occupied
     */
    @PostMapping("/seats/{seat}/hold")
    @ResponseStatus(HttpStatus.CREATED)
    SeatReservations.Hold hold(@PathVariable final String seat) {
        return reservations.hold(seat).orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Seat unavailable"));
    }

    /**
     * Confirms the matching hold before the deadline.
     *
     * @param id hold ID returned at reservation time
     * @throws ResponseStatusException with HTTP 409 if the hold is missing, expired or already confirmed
     */
    @PostMapping("/holds/{id}/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirm(@PathVariable final UUID id) {
        if (!reservations.confirm(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Hold unavailable");
        }
    }
}
