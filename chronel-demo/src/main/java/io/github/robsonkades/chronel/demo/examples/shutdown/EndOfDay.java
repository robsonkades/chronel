package io.github.robsonkades.chronel.demo.examples.shutdown;

import java.math.BigDecimal;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.ChronelShutdown;
import io.github.robsonkades.chronel.scheduler.ChronelTask;

/**
 * Uses the standalone {@code shutdown} profile to finish a batch and close the Spring application.
 */
@Component
@Profile("shutdown")
class EndOfDay {
    /**
     * Labels the payment total in the closing log entry.
     *
     * @param currency currency code for the sample ledger
     */
    record CloseDay(String currency) {
    }

    private final ChronelScheduler scheduler;
    private final ChronelShutdown shutdown;
    private final JdbcClient database;

    /**
     * Connects the final task to the ledger and the application shutdown handle.
     *
     * @param scheduler submits the closing task
     * @param shutdown  requests closure after processing
     * @param database  source of recorded payments
     */
    EndOfDay(final ChronelScheduler scheduler, final ChronelShutdown shutdown, final JdbcClient database) {
        this.scheduler = scheduler;
        this.shutdown = shutdown;
        this.database = database;
    }

    /**
     * Submits the closing task when Spring signals that the application is ready.
     */
    @EventListener(ApplicationReadyEvent.class)
    void start() {
        scheduler.enqueue(new CloseDay("BRL"));
    }

    /**
     * Logs the sum of recorded payments, requests shutdown and returns so the worker can commit the attempt.
     *
     * @param day currency label for the total
     */
    @ChronelTask("close-day")
    public void close(final CloseDay day) {
        final var total = database.sql("select sum(paid) from demo_invoice").query(BigDecimal.class).single();
        JobLog.info("Payments received " + day.currency() + " " + total);
        // Return immediately so the worker can commit this attempt before the context closes.
        shutdown.request();
    }
}
