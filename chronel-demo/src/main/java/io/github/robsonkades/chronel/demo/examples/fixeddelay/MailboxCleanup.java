package io.github.robsonkades.chronel.demo.examples.fixeddelay;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.github.robsonkades.chronel.scheduler.ChronelScheduled;

/**
 * Demonstrates maintenance work whose next run depends on the previous completion time.
 */
@Component
class MailboxCleanup {
    private final JdbcClient database;

    /**
     * Connects the cleanup task to the local mailbox.
     *
     * @param database client for the delivery table
     */
    MailboxCleanup(final JdbcClient database) {
        this.database = database;
    }

    /**
     * Deletes delivered entries older than one day. Pending entries have no delivery timestamp and are retained.
     */
    @ChronelScheduled(name = "cleanup-mailbox", fixedDelay = "1m")
    public void removeOldDeliveries() {
        database.sql("DELETE FROM demo_delivery WHERE delivered_at < ?")
                .param(OffsetDateTime.now(ZoneOffset.UTC).minusDays(1)).update();
    }
}
