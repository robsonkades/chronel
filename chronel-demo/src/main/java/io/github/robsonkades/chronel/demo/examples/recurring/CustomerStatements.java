package io.github.robsonkades.chronel.demo.examples.recurring;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.TaskKey;

/**
 * Schedules one independent recurrence per customer and keeps the most recent statement in memory.
 */
@Service
public class CustomerStatements implements ApplicationRunner {
    /**
     * Identifies the account to read on each occurrence.
     *
     * @param customerId customer whose open balance is calculated
     */
    record CustomerInvoice(long customerId) {
    }

    /**
     * Captures the result of one scheduled balance calculation.
     *
     * @param customerId   owner of the invoices
     * @param outstanding  total billed minus total paid, in BRL
     * @param calculatedAt time the calculation finished
     */
    record Statement(long customerId, BigDecimal outstanding, Instant calculatedAt) {
    }

    private static final String TASK_NAME = "customer-invoice";
    private final ChronelScheduler scheduler;
    private final JdbcClient database;
    private final Map<Long, Statement> latest = new ConcurrentHashMap<>();
    private volatile Map<Long, TaskKey> schedules = Map.of();

    /**
     * Connects recurring submissions to the sample ledger.
     *
     * @param scheduler Chronel submission API
     * @param database  source of invoices and payments
     */
    CustomerStatements(final ChronelScheduler scheduler, final JdbcClient database) {
        this.scheduler = scheduler;
        this.database = database;
    }

    /**
     * Registers a fixed rate for customer 123, a fixed delay for 456 and a zoned cron rule for 789.
     *
     * @param args application arguments, unused
     */
    @Override
    @Transactional
    public void run(final ApplicationArguments args) {
        schedules = Map.ofEntries(
                schedule(123, Schedule.fixedRate(Duration.ofSeconds(5))),
                schedule(456, Schedule.fixedDelay(Duration.ofSeconds(8))),
                schedule(789, Schedule.cron("*/15 * * * * *", ZoneId.of("America/Sao_Paulo")))
        );
    }

    /**
     * Saves the generated key with the recurrence so restarts preserve the schedule and its pause state.
     *
     * @param customerId customer passed on every run
     * @param rule       timing rule stored with the payload
     * @return the customer and its task key
     */
    private Map.Entry<Long, TaskKey> schedule(final long customerId, final Schedule rule) {
        final var existing = database.sql("select task_id from demo_customer_schedule where customer_id = ?")
                .param(customerId).query(String.class).optional();
        if (existing.isPresent()) {
            return Map.entry(customerId, new TaskKey(TASK_NAME, existing.get()));
        }
        final var key = scheduler.scheduleRecurring(new CustomerInvoice(customerId), rule);
        database.sql("insert into demo_customer_schedule (customer_id, task_id) values (?, ?)")
                .params(customerId, key.id()).update();
        return Map.entry(customerId, key);
    }

    /**
     * Reads the current invoice amounts on every execution, so a later payment appears in the next statement.
     *
     * @param invoice customer to include in the calculation
     */
    @ChronelTask(value = TASK_NAME, scheduler = "${demo.invoice.scheduler:}")
    public void calculate(final CustomerInvoice invoice) {
        final var customer = invoice.customerId();
        final var balance = database.sql("select sum(amount - paid) from demo_invoice where customer_id = ?").param(customer).query(BigDecimal.class).single();
        latest.put(customer, new Statement(customer, balance, Instant.now()));
        JobLog.info("Recurring invoice for customer " + customer);
    }

    /**
     * Returns the keys loaded or created at startup.
     *
     * @return an immutable map from customer IDs to recurring task keys
     */
    public Map<Long, TaskKey> schedules() {
        return schedules;
    }

    /**
     * Reads a customer's cached statement.
     *
     * @param customerId owner of the statement
     * @return the latest result, or {@code null} if none has been calculated
     */
    @Nullable Statement latest(final long customerId) {
        return latest.get(customerId);
    }
}
