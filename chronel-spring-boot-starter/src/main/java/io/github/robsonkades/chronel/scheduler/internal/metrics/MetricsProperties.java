package io.github.robsonkades.chronel.scheduler.internal.metrics;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;

/**
 * Optional Micrometer instrumentation for the application.
 *
 * @param enabled  Enable task and pool metrics when a meter registry is available.
 * @param database Background sampling of the entire task table.
 */
@ConfigurationProperties("chronel.metrics")
public record MetricsProperties(@DefaultValue("true") boolean enabled, @DefaultValue Database database) {
    /**
     * Controls the queue snapshot shared by all scrapes.
     *
     * @param enabled         Sample pending, overdue and paused tasks across all workers sharing the table.
     * @param refreshInterval Wait between database samples, at least one millisecond.
     */
    public record Database(@DefaultValue("false") boolean enabled, @DefaultValue("30s") Duration refreshInterval) {
        /**
         * Validates the fixed delay used by the queue sampler.
         *
         * @throws ChronelConfigurationException if the refresh interval is below one millisecond
         */
        public Database {
            if (refreshInterval.compareTo(Duration.ofMillis(1)) < 0) {
                throw new ChronelConfigurationException(
                        "chronel.metrics.database.refresh-interval must be at least 1 ms");
            }
        }
    }
}
