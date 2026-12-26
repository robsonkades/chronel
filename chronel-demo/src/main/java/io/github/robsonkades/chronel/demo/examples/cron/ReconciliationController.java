package io.github.robsonkades.chronel.demo.examples.cron;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Lets a caller settle an invoice and observe the result of the next scheduled scan.
 */
@RestController
class ReconciliationController {
    private final InvoiceReconciliation reconciliation;
    private final JdbcClient database;

    /**
     * Uses the same ledger as the scheduled reconciliation.
     *
     * @param reconciliation source of the latest snapshot
     * @param database       client for recording payments
     */
    ReconciliationController(final InvoiceReconciliation reconciliation, final JdbcClient database) {
        this.reconciliation = reconciliation;
        this.database = database;
    }

    /**
     * Reads {@code GET /reconciliation} without triggering an extra scan.
     *
     * @return the last report, or HTTP 204 before the first scan
     */
    @GetMapping("/reconciliation")
    ResponseEntity<InvoiceReconciliation.Report> report() {
        final var report = reconciliation.latest();
        return report == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(report);
    }

    /**
     * Records full payment locally. The current report stays unchanged until the next scan.
     *
     * @param number invoice to settle
     * @throws ResponseStatusException with HTTP 404 if the invoice does not exist
     */
    @PostMapping("/invoices/{number}/settle")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void settle(@PathVariable final long number) {
        if (database.sql("update demo_invoice set paid = amount where number = ?").param(number).update() == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }
}
