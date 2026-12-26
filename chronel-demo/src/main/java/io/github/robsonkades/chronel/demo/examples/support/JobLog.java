package io.github.robsonkades.chronel.demo.examples.support;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shows which thread executes each step across the scheduler examples.
 */
public final class JobLog {
    private static final Logger LOG = LoggerFactory.getLogger(JobLog.class);

    /**
     * Keeps the logging helper static.
     */
    private JobLog() {
    }

    /**
     * Logs the message with the current thread name and its virtual-thread flag.
     *
     * @param message event to identify in the demo log
     */
    public static void info(final String message) {
        final var thread = Thread.currentThread();
        LOG.info("{} | thread={} virtual={}", message, thread.getName(), thread.isVirtual());
    }
}
