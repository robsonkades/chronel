/**
 * Schedule a one-time task for a future instant with {@link SeatReservations}.
 *
 * <p>Use {@code POST /seats/A1/hold} and check {@code GET /seats}. Leave the hold unconfirmed to see A1 return after about 30 seconds,
 * or send {@code POST /holds/{id}/confirm} before the deadline. The expiration handler checks the original hold ID.
 * For a delayed invoice, {@link JobController} also accepts {@code POST /jobs}.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.schedule;

import org.jspecify.annotations.NullMarked;
