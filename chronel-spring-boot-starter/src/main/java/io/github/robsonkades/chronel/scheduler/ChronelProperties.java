package io.github.robsonkades.chronel.scheduler;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;

/**
 * Worker settings bound from properties under {@code chronel}.
 * Counts must be positive. The worker caps each acquisition at its available capacity.
 *
 * <h2>Spring Boot defaults</h2>
 * <p>All property names below include the prefix. The worker budget applies to
 * each application instance across all its schedulers. A bounded scheduler may
 * reduce the available slots further. The batch size limits one acquisition
 * transaction and does not increase the worker budget.
 * {@snippet lang = "properties":
 * chronel.poll-interval=1s
 * chronel.heartbeat-interval=10s
 * chronel.lease-duration=60s
 * chronel.retry-delay=30s
 * chronel.max-attempts=3
 * chronel.workers=4
 * chronel.batch-size=4
 * chronel.acquisition=auto
 * chronel.batch-completions=false
 * chronel.startup-delay=0s
 *}
 *
 * <h2>Timing and recovery</h2>
 * <p>Startup delay applies after static recurrence registration. Local
 * notifications can shorten an idle wait once polling starts. If a worker
 * cannot renew before lease expiry, another worker may recover the row and
 * count the expired attempt as a failure. Include database delays when
 * choosing a lease duration. The minimum is two heartbeat intervals.
 *
 * <p>With grouped completions enabled on a supported layout, successful
 * attempts from the same acquisition can share a transaction. A failed
 * acknowledgement transaction can leave multiple attempts awaiting recovery.
 * Handler failures follow the individual retry path.
 *
 * <p>See {@link ChronelAutoConfiguration} for activation, payload and metrics
 * properties that are configured outside this record.
 *
 * @param pollInterval      Maximum idle wait between task scans, at least one millisecond.
 * @param heartbeatInterval Interval between lease renewals and recovery scans, at least one millisecond.
 * @param leaseDuration     Time before a claim expires, at least twice the heartbeat interval.
 * @param retryDelay        Wait after a failed attempt, at least one millisecond.
 * @param maxAttempts       Maximum attempts per occurrence, including the first.
 * @param workers           Maximum concurrent claims across all pools of each worker.
 * @param batchSize         Maximum number of claims acquired in one transaction.
 * @param acquisition       Database acquisition strategy.
 * @param batchCompletions  Whether to group successful completions on PostgreSQL, SQL Server or striped MySQL.
 * @param startupDelay      Non-negative delay after registration before polling and recovery begin.
 */
@ConfigurationProperties("chronel")
public record ChronelProperties(@DefaultValue("1s") Duration pollInterval,
                                @DefaultValue("10s") Duration heartbeatInterval,
                                @DefaultValue("60s") Duration leaseDuration,
                                @DefaultValue("30s") Duration retryDelay, @DefaultValue("3") int maxAttempts,
                                @DefaultValue("4") int workers, @DefaultValue("4") int batchSize,
                                @DefaultValue("AUTO") Acquisition acquisition,
                                @DefaultValue("false") boolean batchCompletions,
                                @DefaultValue("0s") Duration startupDelay) {
    /**
     * Creates settings with immediate startup and individual completions.
     *
     * @param pollInterval      Maximum idle wait between task scans, at least one millisecond.
     * @param heartbeatInterval Interval between lease renewals and recovery scans, at least one millisecond.
     * @param leaseDuration     Time before a claim expires, at least twice the heartbeat interval.
     * @param retryDelay        Wait after a failed attempt, at least one millisecond.
     * @param maxAttempts       Maximum attempts per occurrence, including the first.
     * @param workers           Maximum concurrent claims across all pools of each worker.
     * @param batchSize         Maximum number of claims acquired in one transaction.
     * @param acquisition       Database acquisition strategy.
     * @throws ChronelConfigurationException if a duration or count is outside its allowed range
     */
    public ChronelProperties(
            final Duration pollInterval,
            final Duration heartbeatInterval,
            final Duration leaseDuration,
            final Duration retryDelay,
            final int maxAttempts,
            final int workers,
            final int batchSize,
            final Acquisition acquisition
    ) {
        this(
                pollInterval,
                heartbeatInterval,
                leaseDuration,
                retryDelay,
                maxAttempts,
                workers,
                batchSize,
                acquisition,
                false
        );
    }

    /**
     * Creates settings with immediate startup.
     *
     * @param pollInterval      Maximum idle wait between task scans, at least one millisecond.
     * @param heartbeatInterval Interval between lease renewals and recovery scans, at least one millisecond.
     * @param leaseDuration     Time before a claim expires, at least twice the heartbeat interval.
     * @param retryDelay        Wait after a failed attempt, at least one millisecond.
     * @param maxAttempts       Maximum attempts per occurrence, including the first.
     * @param workers           Maximum concurrent claims across all pools of each worker.
     * @param batchSize         Maximum number of claims acquired in one transaction.
     * @param acquisition       Database acquisition strategy.
     * @param batchCompletions  Whether to group successful completions on PostgreSQL, SQL Server or striped MySQL.
     * @throws ChronelConfigurationException if a duration or count is outside its allowed range
     */
    public ChronelProperties(
            final Duration pollInterval,
            final Duration heartbeatInterval,
            final Duration leaseDuration,
            final Duration retryDelay,
            final int maxAttempts,
            final int workers,
            final int batchSize,
            final Acquisition acquisition,
            final boolean batchCompletions
    ) {
        this(
                pollInterval,
                heartbeatInterval,
                leaseDuration,
                retryDelay,
                maxAttempts,
                workers,
                batchSize,
                acquisition,
                batchCompletions,
                Duration.ZERO
        );
    }

    /**
     * Validates worker timing and capacity settings.
     *
     * @throws ChronelConfigurationException if a duration or count is outside its allowed range
     */
    @ConstructorBinding
    public ChronelProperties {
        if (startupDelay.isNegative()) {
            throw new ChronelConfigurationException("chronel.startup-delay must not be negative, got " + startupDelay);
        }
        validate("poll-interval", pollInterval);
        validate("heartbeat-interval", heartbeatInterval);
        validate("retry-delay", retryDelay);
        if (leaseDuration.compareTo(heartbeatInterval.multipliedBy(2)) < 0) {
            throw new ChronelConfigurationException("chronel.lease-duration must span at least two heartbeats");
        }
        if (maxAttempts < 1 || workers < 1 || batchSize < 1) {
            throw new ChronelConfigurationException(
                    "chronel.max-attempts, chronel.workers and chronel.batch-size must be positive");
        }
    }

    /**
     * Rejects sub-millisecond timing settings before starting any timer.
     *
     * @param name  property suffix used in the diagnostic
     * @param value duration supplied by the application
     * @throws ChronelConfigurationException if the duration is shorter than one millisecond
     */
    private static void validate(final String name, final Duration value) {
        if (value.compareTo(Duration.ofMillis(1)) < 0) {
            throw new ChronelConfigurationException("chronel." + name + " must be at least 1 ms, got " + value);
        }
    }

    /**
     * Selects how JDBC queries restrict acquisition to registered definitions.
     * Bind with {@code chronel.acquisition}, for example {@code sqlserver-output}.
     * Install the matching schema before starting a worker. Changing this
     * setting does not convert an existing queue to a different layout.
     *
     * <p>Striped modes select from the first eligible lane in a rotating
     * search. Due time, priority and key ordering apply within that lane.
     * Use the standard layout when ordering across lanes matters.
     */
    public enum Acquisition {
        /**
         * Detect the database and use its default query.
         */
        AUTO,

        /**
         * Filter acquisition and recovery through {@code chronel_registry}.
         * Enable the registry in the standard installer for H2, MySQL,
         * PostgreSQL or SQL Server. SQL Server also requires {@code chronel_due}.
         */
        REGISTRY,

        /**
         * Join the PostgreSQL registry table. Requires the optional registry schema.
         */
        POSTGRESQL_JOIN,

        /**
         * Grant up to 512 rows using SQL Server UPDATE OUTPUT and the {@code chronel_due} index.
         */
        SQLSERVER_OUTPUT,

        /**
         * Rotate across 32 ranges with {@code schema-sqlserver-striped.sql}.
         * Requires the registry, {@code chronel_lane} index and permission to
         * advance the shared {@code chronel_turn} sequence.
         */
        SQLSERVER_STRIPED,

        /**
         * Rotate across 32 ranges with {@code schema-mysql-striped.sql}.
         * Requires MySQL 8, the registry and the lane-prefixed primary key.
         * Keep the database session on UTC.
         */
        MYSQL_STRIPED
    }
}
