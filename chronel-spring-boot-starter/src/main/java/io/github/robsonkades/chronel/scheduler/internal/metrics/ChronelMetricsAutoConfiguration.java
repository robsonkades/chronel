package io.github.robsonkades.chronel.scheduler.internal.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

import io.github.robsonkades.chronel.scheduler.ChronelAutoConfiguration;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * Creates the optional configuration once Spring has selected a meter registry.
 */
@AutoConfiguration(after = ChronelAutoConfiguration.class, afterName = "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration")
@ConditionalOnClass(MeterRegistry.class)
@ConditionalOnSingleCandidate(MeterRegistry.class)
@ConditionalOnBean(TaskRegistry.class)
@ConditionalOnProperty(name = "chronel.metrics.enabled", matchIfMissing = true)
@EnableConfigurationProperties(MetricsProperties.class)
public class ChronelMetricsAutoConfiguration {

    /**
     * Creates the Spring configuration for optional Micrometer instrumentation.
     */
    public ChronelMetricsAutoConfiguration() {
    }

    /**
     * Installs task and pool instrumentation when metrics are enabled.
     *
     * @param meters application meter registry
     * @return the worker instrumentation backed by Micrometer
     */
    @Bean
    ChronelMetrics chronelMetrics(final MeterRegistry meters) {
        return new MicrometerChronelMetrics(meters);
    }

    /**
     * Creates the opt-in sampler independently of worker admission.
     *
     * @param meters     application meter registry
     * @param gateway    queue operations bound to the application's data source
     * @param properties database sampling settings
     * @return the background queue sampler
     */
    @Bean
    @ConditionalOnProperty(name = "chronel.metrics.database.enabled", havingValue = "true")
    DatabaseMetrics chronelDatabaseMetrics(
            final MeterRegistry meters,
            @Lazy final TaskGateway gateway,
            final MetricsProperties properties
    ) {
        return new DatabaseMetrics(meters, gateway, properties.database().refreshInterval());
    }
}
