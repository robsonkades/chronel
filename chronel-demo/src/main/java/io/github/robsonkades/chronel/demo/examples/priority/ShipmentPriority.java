package io.github.robsonkades.chronel.demo.examples.priority;

import java.time.Instant;

import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.Task;

/**
 * Demonstrates priority as a tie-breaker for two shipments due at the same instant.
 */
@Configuration(proxyBeanMethods = false)
@Profile("priority")
@RegisterReflectionForBinding(ShipmentPriority.Shipment.class)
class ShipmentPriority {
    /**
     * Groups the shipment handler and its startup submissions.
     */
    ShipmentPriority() {
    }

    /**
     * Identifies the shipping service in the execution log.
     *
     * @param service standard or express shipping
     */
    record Shipment(String service) {
    }

    /**
     * Defines the handler shared by both priority levels.
     *
     * @return the registered shipment task
     */
    @Bean
    Task.OneTime<Shipment> dispatch() {
        return new Task.OneTime<>("dispatch", Shipment.class, shipment -> JobLog.info("Dispatched " + shipment.service()));
    }

    /**
     * Commits the two submissions together so the single worker can compare both priorities.
     *
     * @param scheduler    Chronel submission API
     * @param dispatch     registered shipment definition
     * @param transactions transaction boundary for both queue inserts
     * @return a startup runner that submits standard first and express with higher priority
     */
    @Bean
    ApplicationRunner submitShipments(final ChronelScheduler scheduler, final Task.OneTime<Shipment> dispatch, final TransactionTemplate transactions) {
        // Publish both rows together. The priority profile uses one worker so the order is visible.
        return args -> transactions.executeWithoutResult(status -> {
            final var due = Instant.now();
            scheduler.schedule(dispatch, "order-41", new Shipment("standard"), due, 0);
            scheduler.schedule(dispatch, "order-42", new Shipment("express"), due, 10);
        });
    }
}
