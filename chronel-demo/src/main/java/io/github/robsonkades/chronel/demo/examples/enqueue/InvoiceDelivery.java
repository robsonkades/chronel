package io.github.robsonkades.chronel.demo.examples.enqueue;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import io.github.robsonkades.chronel.scheduler.TaskKey;

/**
 * Queues typed invoice requests and records their delivery in the local mailbox. Submission and registration share a
 * transaction, so a worker cannot observe a partially created delivery.
 */
@Service
public class InvoiceDelivery implements ApplicationRunner {
    /**
     * Carries only the mailbox lookup key through the queue.
     *
     * @param accessKey stable identifier reused across attempts for one delivery
     */
    record Invoice(@JsonProperty("accesskey") String accessKey) {
    }

    private final ChronelScheduler scheduler;
    private final JdbcClient database;

    /**
     * Uses the same transaction for the queue and mailbox writes.
     *
     * @param scheduler Chronel submission API
     * @param database  client for the local mailbox
     */
    InvoiceDelivery(final ChronelScheduler scheduler, final JdbcClient database) {
        this.scheduler = scheduler;
        this.database = database;
    }

    /**
     * Queues invoice 1001 at startup unless the mailbox already contains the sample delivery.
     *
     * @param args application arguments, unused
     */
    @Override
    @Transactional
    public void run(final ApplicationArguments args) {
        final var key = "demo-now";
        final var existing = database.sql("select id from demo_delivery where access_key = ?")
                .param(key).query(String.class).optional();
        if (existing.isEmpty()) {
            enqueue(1001, key);
        }
    }

    /**
     * Makes the invoice eligible for delivery when the transaction commits.
     *
     * @param number    invoice number
     * @param accessKey unique mailbox lookup key
     * @return the key assigned by Chronel
     * @throws ResponseStatusException with HTTP 404 if the invoice does not exist
     */
    @Transactional
    public TaskKey enqueue(final long number, final String accessKey) {
        final var key = scheduler.enqueue(new Invoice(accessKey));
        return registerDelivery(number, accessKey, key);
    }

    /**
     * Defers delivery until the requested instant.
     *
     * @param number invoice number
     * @param when   earliest execution time
     * @return the key assigned by Chronel
     * @throws ResponseStatusException with HTTP 404 if the invoice does not exist
     */
    @Transactional
    public TaskKey schedule(final long number, final Instant when) {
        final var accessKey = UUID.randomUUID().toString();
        final var key = scheduler.schedule(new Invoice(accessKey), when);
        return registerDelivery(number, accessKey, key);
    }

    /**
     * Links a new task to an existing invoice or rolls back the submission.
     *
     * @param number    invoice number
     * @param accessKey handler lookup key
     * @param key       queued instance
     * @return the same task key for the caller
     * @throws ResponseStatusException with HTTP 404 if the invoice does not exist
     */
    private TaskKey registerDelivery(final long number, final String accessKey, final TaskKey key) {
        final var inserted = database.sql("""
                insert into demo_delivery (id, access_key, invoice_number)
                select ?, ?, number from demo_invoice where number = ?
                """).params(key.id(), accessKey, number).update();
        if (inserted == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return key;
    }

    /**
     * Marks a pending entry as delivered. A repeated attempt leaves the original timestamp intact.
     *
     * @param invoice lookup key decoded from the task payload
     */
    @ChronelTask("send-invoice")
    public void deliver(final Invoice invoice) {
        // A retry must preserve the original delivery time.
        final var delivered = database.sql("""
                update demo_delivery set delivered_at = ?
                where access_key = ? and delivered_at is null
                """).params(OffsetDateTime.now(ZoneOffset.UTC), invoice.accessKey()).update();
        if (delivered == 1) {
            JobLog.info("Invoice " + invoice.accessKey());
        }
    }
}
