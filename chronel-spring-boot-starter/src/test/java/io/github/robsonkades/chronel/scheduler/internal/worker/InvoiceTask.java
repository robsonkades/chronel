package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.UUID;

import example.HostApplication.Invoice;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.env.StandardEnvironment;
import tools.jackson.databind.ObjectMapper;

import io.github.robsonkades.chronel.scheduler.Task;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * Registers a typed handler and serializes an invoice through the same registry used for execution.
 */
final class InvoiceTask {
    final TaskRegistry registry;
    final Claim claim;

    InvoiceTask(final Task.Handler<Invoice> handler) {
        final var beans = new DefaultListableBeanFactory();
        final var task = new Task.OneTime<>("invoice", Invoice.class, handler);
        beans.registerSingleton(task.name(), task);
        registry = new TaskRegistry(beans, new StandardEnvironment(), new ObjectMapper());
        registry.afterSingletonsInstantiated();

        final var payload = registry.encode(task, new Invoice(42017));
        claim = new Claim(new TaskKey(task.name(), "order-1042"), UUID.randomUUID(), payload);
    }
}
