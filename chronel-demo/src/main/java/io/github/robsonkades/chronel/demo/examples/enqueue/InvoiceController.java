package io.github.robsonkades.chronel.demo.examples.enqueue;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.robsonkades.chronel.scheduler.TaskKey;

/**
 * Exposes immediate submission and lookup of deliveries in the local mailbox.
 */
@RestController
class InvoiceController {
    private final InvoiceDelivery delivery;
    private final JdbcClient database;

    /**
     * Connects the HTTP API to the delivery service and its local mailbox.
     *
     * @param delivery handler and submission service
     * @param database client for reading mailbox entries
     */
    InvoiceController(final InvoiceDelivery delivery, final JdbcClient database) {
        this.delivery = delivery;
        this.database = database;
    }

    /**
     * Queues a new delivery with a unique access key.
     *
     * @param number invoice number in the sample ledger
     * @return HTTP 202 with a task key whose ID can be used at {@code GET /deliveries/{id}}
     * @throws ResponseStatusException with HTTP 404 if the invoice does not exist
     */
    @PostMapping("/invoices/{number}/send")
    @ResponseStatus(HttpStatus.ACCEPTED)
    TaskKey send(@PathVariable final long number) {
        return delivery.enqueue(number, UUID.randomUUID().toString());
    }

    /**
     * Looks up the mailbox entry even after the completed task has left the queue.
     *
     * @param id task ID returned by the submission
     * @return the pending or delivered invoice
     * @throws ResponseStatusException with HTTP 404 if the entry is absent
     */
    @GetMapping("/deliveries/{id}")
    Delivery find(@PathVariable final String id) {
        return database.sql("""
                SELECT d.invoice_number, i.customer_id, i.amount, d.delivered_at
                FROM demo_delivery d JOIN demo_invoice i ON i.number = d.invoice_number
                WHERE d.id = ?
                """).param(id).query(Delivery.class).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /**
     * Shows the invoice associated with a task and whether its handler has run.
     *
     * @param invoiceNumber number in the sample ledger
     * @param customerId    owner of the invoice
     * @param amount        invoice amount in BRL
     * @param deliveredAt   first delivery time, or {@code null} while pending
     */
    record Delivery(long invoiceNumber, long customerId, BigDecimal amount, @Nullable OffsetDateTime deliveredAt) {
    }
}
