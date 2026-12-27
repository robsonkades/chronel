package io.github.robsonkades.chronel.demo.examples.cron;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.ChronelScheduled;

/**
 * Compares invoice amounts with recorded payments on each cron tick.
 */
@Component
class InvoiceReconciliation {
    private final JdbcClient database;
    private volatile @Nullable Report latest;

    /**
     * Connects the scheduled scan to the sample ledger.
     *
     * @param database JDBC client for the demo invoices
     */
    InvoiceReconciliation(final JdbcClient database) {
        this.database = database;
    }

    /**
     * Replaces the previous report with all current discrepancies, including an empty list when every invoice is
     * settled.
     */
    @ChronelScheduled(name = "reconcile", cron = "* * * * * *")
    public void reconcile() {
        final var differences = database.sql("""
                SELECT number, amount, paid, amount - paid AS outstanding
                FROM demo_invoice WHERE amount <> paid ORDER BY number
                """).query(Difference.class).list();
        latest = new Report(Instant.now(), List.copyOf(differences));
        JobLog.info("Reconciliation completed");
    }

    /**
     * Reads the last completed scan without querying the ledger again.
     *
     * @return the latest report, or {@code null} before the first scan
     */
    @Nullable Report latest() {
        return latest;
    }

    /**
     * Describes an invoice whose payment differs from the billed amount.
     *
     * @param number      invoice number
     * @param amount      amount billed in BRL
     * @param paid        payments recorded in BRL
     * @param outstanding billed amount minus recorded payments
     */
    record Difference(long number, BigDecimal amount, BigDecimal paid, BigDecimal outstanding) {
    }

    /**
     * Captures the result of one scan so readers see a consistent list and timestamp.
     *
     * @param checkedAt   time the scan completed
     * @param differences unmatched invoices in invoice number order
     */
    record Report(Instant checkedAt, List<Difference> differences) {
    }
}
