package io.github.robsonkades.chronel.demo.examples.schedule;

import java.time.Instant;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import io.github.robsonkades.chronel.demo.examples.enqueue.InvoiceDelivery;

/**
 * Schedules a delayed delivery through the original demo endpoint.
 */
@RestController
class JobController {
    private final InvoiceDelivery invoices;

    /**
     * Connects the quick-start route to the invoice example.
     *
     * @param invoices service that submits the delivery
     */
    JobController(final InvoiceDelivery invoices) {
        this.invoices = invoices;
    }

    /**
     * Schedules invoice 1001 for 30 seconds after the request. Both {@code POST /jobs} and {@code GET /jobs} create a
     * new delivery on every call.
     *
     * @return the task key as plain text
     */
    @RequestMapping(path = "/jobs", method = {RequestMethod.GET, RequestMethod.POST})
    String scheduleInvoice() {
        return invoices.schedule(1001, Instant.now().plusSeconds(30)).toString();
    }
}
