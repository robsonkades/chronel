package io.github.robsonkades.chronel.demo.examples.customschedule;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.Task;

/**
 * Registers the custom calendar as a recurring task in the {@code custom} profile.
 */
@Configuration(proxyBeanMethods = false)
@Profile("custom")
class SettlementConfiguration {
    /**
     * Provides the recurring task for the custom calendar profile.
     */
    SettlementConfiguration() {
    }

    /**
     * Logs a preview at startup and queries the payment total when the worker runs the task.
     *
     * @param database source of the payment amounts
     * @return the recurring definition with a São Paulo settlement calendar
     */
    @Bean
    Task.Recurring settlement(final JdbcClient database) {
        final var zone = ZoneId.of("America/Sao_Paulo");
        final var rule = new SettlementSchedule(zone, Set.of(LocalDate.of(2027, 1, 1)));
        final var now = Instant.now();
        JobLog.info("Next settlement " + rule.next(now, now).atZone(zone));
        return new Task.Recurring(
                "settlement", rule, () -> {
            final var total = database.sql("SELECT SUM(paid) FROM demo_invoice").query(BigDecimal.class).single();
            JobLog.info("Settlement total BRL " + total);
        }
        );
    }
}
