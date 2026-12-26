package io.github.robsonkades.chronel.demo.examples.taskbeans;

import java.time.Duration;
import java.time.Instant;

import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.Task;

/**
 * Demonstrates explicit task selection when two registered beans accept the same input class.
 */
@Configuration(proxyBeanMethods = false)
@Profile("beans")
@RegisterReflectionForBinding(AccountTasks.Account.class)
class AccountTasks {
    /**
     * Groups the task definitions for the beans profile.
     */
    AccountTasks() {
    }

    /**
     * Identifies a customer's ledger entries.
     *
     * @param customerId customer to query
     */
    record Account(long customerId) {
    }

    /**
     * Defines a handler that lists invoices with an unpaid balance.
     *
     * @param database source of invoice amounts
     * @return the open-invoice task
     */
    @Bean
    Task.OneTime<Account> openInvoices(final JdbcClient database) {
        return new Task.OneTime<>(
                "open-invoices", Account.class, account -> {
            final var numbers = database
                    .sql("select number from demo_invoice where customer_id = ? and paid < amount order by number")
                    .param(account.customerId())
                    .query(Long.class)
                    .list();
            JobLog.info("Open invoices for " + account.customerId() + " " + numbers);
        }
        );
    }

    /**
     * Defines a second handler for the same input type that lists fully paid invoices.
     *
     * @param database source of payments
     * @return the payment-history task
     */
    @Bean
    Task.OneTime<Account> paymentHistory(final JdbcClient database) {
        return new Task.OneTime<>(
                "payment-history", Account.class, account -> {
            final var numbers = database
                    .sql("select number from demo_invoice where customer_id = ? and paid = amount order by number")
                    .param(account.customerId())
                    .query(Long.class)
                    .list();
            JobLog.info("Paid invoices for " + account.customerId() + " " + numbers);
        }
        );
    }

    /**
     * Selects each registered bean explicitly to avoid ambiguous type-based routing.
     *
     * @param scheduler Chronel submission API
     * @param open      one-time query for outstanding invoices
     * @param paid      query repeated five seconds after each completion
     * @return the startup runner that submits both queries for account 456
     */
    @Bean
    ApplicationRunner selectHandler(
            final ChronelScheduler scheduler,
            @Qualifier("openInvoices") final Task.OneTime<Account> open,
            @Qualifier("paymentHistory") final Task.OneTime<Account> paid
    ) {
        return args -> {
            // Both handlers accept Account, so pass the exact registered bean.
            final var account = new Account(456);
            scheduler.schedule(open, "open-456", account, Instant.now());
            scheduler.scheduleRecurring(paid, account, Schedule.fixedDelay(Duration.ofSeconds(5)));
        };
    }

    /**
     * Registers a separate payload-free summary on a ten-second fixed rate.
     *
     * @param database source of invoice amounts
     * @return the recurring summary definition
     */
    @Bean
    Task.Recurring unpaidInvoiceCount(final JdbcClient database) {
        return new Task.Recurring(
                "unpaid-count", Schedule.fixedRate(Duration.ofSeconds(10)), () -> {
            final var count = database.sql("select count(*) from demo_invoice where paid < amount").query(Integer.class).single();
            JobLog.info("Unpaid invoices " + count);
        }
        );
    }
}
