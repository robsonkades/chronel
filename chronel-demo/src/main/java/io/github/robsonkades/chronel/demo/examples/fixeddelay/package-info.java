/**
 * Run {@link MailboxCleanup} one minute after the previous cleanup finishes.
 *
 * <p>Only delivered entries older than one day qualify. To observe removal without waiting a day,
 * backdate a delivery in the demo H2 console and check it again after the next run.
 */
@NullMarked
package io.github.robsonkades.chronel.demo.examples.fixeddelay;

import org.jspecify.annotations.NullMarked;
