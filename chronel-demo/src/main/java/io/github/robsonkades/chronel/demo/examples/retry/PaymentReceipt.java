package io.github.robsonkades.chronel.demo.examples.retry;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import io.github.robsonkades.chronel.scheduler.TaskKey;

/**
 * Shows how the {@code retry} profile handles a receipt requested before its invoice is fully paid.
 */
@RestController
@Profile("retry")
class PaymentReceipt implements ApplicationRunner {
    /**
     * Identifies the invoice to recheck on each attempt.
     *
     * @param invoiceNumber number in the sample ledger
     */
    record Receipt(long invoiceNumber) {
    }

    /**
     * Reports progress across automatic attempts and manual resumption.
     *
     * @param attempts total handler invocations since startup
     * @param issuedAt issue time, or {@code null} until a payment check succeeds
     */
    record Status(int attempts, @Nullable Instant issuedAt) {
    }

    private static final TaskKey KEY = new TaskKey("issue-receipt", "invoice-1002");
    private final ChronelScheduler scheduler;
    private final JdbcClient database;
    private final AtomicInteger attempts = new AtomicInteger();
    private volatile @Nullable Instant issuedAt;

    /**
     * Connects the receipt task to the same local ledger used for settlement.
     *
     * @param scheduler submits and resumes the receipt
     * @param database  source of payment status
     */
    PaymentReceipt(final ChronelScheduler scheduler, final JdbcClient database) {
        this.scheduler = scheduler;
        this.database = database;
    }

    /**
     * Schedules a receipt for partially paid invoice 1002 using a stable ID.
     *
     * @param args application arguments, unused
     */
    @Override
    public void run(final ApplicationArguments args) {
        scheduler.schedule(new Receipt(1002), KEY.id(), Instant.now());
    }

    /**
     * Checks the current payment and records the issue time only after full settlement.
     *
     * @param receipt invoice to verify
     * @throws PaymentPendingException if the invoice still has an outstanding balance
     */
    @ChronelTask("issue-receipt")
    public void issue(final Receipt receipt) {
        attempts.incrementAndGet();
        final var paid = database.sql("select paid = amount from demo_invoice where number = ?").param(receipt.invoiceNumber()).query(Boolean.class).single();
        if (!paid) {
            // Chronel schedules the next attempt according to the retry policy.
            throw new PaymentPendingException();
        }
        issuedAt = Instant.now();
        JobLog.info("Receipt issued for invoice " + receipt.invoiceNumber());
    }

    /**
     * Reports both successful and failed invocations.
     *
     * @return the attempt count and latest issue time
     */
    @GetMapping("/receipts/1002")
    Status status() {
        return new Status(attempts.get(), issuedAt);
    }

    /**
     * Resumes the original task after settlement. Chronel resets the retry budget for an exhausted task.
     *
     * @throws ResponseStatusException with HTTP 404 if the task is absent or has already completed
     */
    @PostMapping("/receipts/1002/resume")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resume() {
        if (!scheduler.resume(KEY)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    /**
     * Signals that the receipt handler should fail this attempt until payment is complete.
     */
    private static final class PaymentPendingException extends RuntimeException {
    }
}
