/**
 * Run a payload-free reconciliation every second with {@link InvoiceReconciliation}.
 *
 * <p>Read {@code GET /reconciliation}, submit {@code POST /invoices/1002/settle}, then read the next report.
 * Invoice 1002 disappears from the list of differences while invoice 1004 remains outstanding.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.cron;

import org.jspecify.annotations.NullMarked;
