/**
 * Queue work for immediate execution with {@link InvoiceDelivery} and a typed {@code @ChronelTask}.
 *
 * <p>Send {@code POST /invoices/1001/send}, then use the returned task ID in {@code GET /deliveries/{id}}.
 * The task and mailbox entry commit together. Once the worker processes the invoice, the delivery timestamp remains available in H2.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.enqueue;

import org.jspecify.annotations.NullMarked;
