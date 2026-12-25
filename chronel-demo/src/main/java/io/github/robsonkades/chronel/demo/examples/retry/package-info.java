/**
 * Observe a failed handler, automatic retries and manual recovery with {@link PaymentReceipt}.
 *
 * <p>Use the {@code retry} profile. Wait for three attempts at {@code GET /receipts/1002}, then send
 * {@code POST /invoices/1002/settle} followed by {@code POST /receipts/1002/resume}.
 * The fourth attempt issues the receipt. The demo counter includes attempts made before the resume.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.retry;

import org.jspecify.annotations.NullMarked;
