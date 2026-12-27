package io.github.robsonkades.chronel.scheduler;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import io.github.robsonkades.chronel.scheduler.internal.metrics.ChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGatewayFactory;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;
import io.github.robsonkades.chronel.scheduler.internal.worker.PollSignal;
import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

/**
 * Configures the scheduler when a single or primary data source is available.
 * Set {@code chronel.worker-enabled=false} for a producer-only application or
 * {@code chronel.enabled=false} to disable the starter.
 *
 * <p>The default configuration enables the starter and local worker. A
 * producer-only node still discovers handlers for input resolution and
 * control by definition name. It does not poll, recover expired work,
 * register static schedules or expose {@link ChronelShutdown}.
 *
 * <h2>Payloads</h2>
 * <p>Provide a Jackson mapper and a JDBC template for the queue data source.
 * Chronel derives a mapper with default typing disabled. The positive
 * {@code chronel.payload.max-chars} limit defaults to 1,048,576 UTF-16 units.
 * It applies after writing JSON and before reading it on a worker. The
 * database column may impose a smaller limit. Use compatible codecs and
 * limits on all nodes that handle the same task.
 *
 * <h2>Monitoring</h2>
 * <p>With a single or primary Micrometer registry, {@code chronel.metrics.enabled}
 * defaults to {@code true}. Task instruments measure handler activity,
 * execution duration, dispatch delay, retries and rejections. Pool instruments
 * report activity, capacity, availability and acquisition time.
 *
 * <p>Set {@code chronel.metrics.database.enabled=true} to sample the entire
 * queue, even on a producer-only node. The sampler refreshes pending, overdue
 * and paused counts every {@code chronel.metrics.database.refresh-interval}
 * (default {@code 30s}, minimum {@code 1ms}). Scrapes read the cached snapshot.
 * A missing or failed sample yields {@code NaN}. Disabling metrics also
 * disables the sampler.
 *
 * @see ChronelProperties
 * @see ChronelScheduler
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@ConditionalOnSingleCandidate(DataSource.class)
@ConditionalOnProperty(name = "chronel.enabled", matchIfMissing = true)
@EnableConfigurationProperties(ChronelProperties.class)
public class ChronelAutoConfiguration {

    /**
     * Creates the auto-configuration discovered by Spring Boot.
     */
    public ChronelAutoConfiguration() {
    }

    /**
     * Collects annotated handlers and task beans after eager singleton creation.
     *
     * @param beans       application bean factory
     * @param environment source of application properties and placeholders
     * @param mapper      host mapper whose codecs are retained for payloads
     * @return the shared definition registry
     */
    @Bean
    TaskRegistry chronelTaskRegistry(
            final ConfigurableListableBeanFactory beans,
            final Environment environment,
            final ObjectMapper mapper
    ) {
        return new TaskRegistry(beans, environment, mapper);
    }

    /**
     * Defers dialect selection until the registry can supply a complete set of names.
     *
     * @param jdbc       JDBC template for the queue data source
     * @param registry   local task definitions and payload codecs
     * @param properties validated worker settings
     * @return the JDBC gateway selected from connection metadata
     */
    @Bean
    @Lazy
    TaskGateway chronelTaskGateway(
            final JdbcTemplate jdbc,
            final TaskRegistry registry,
            final ChronelProperties properties
    ) {
        // Task definitions are discovered after eager singleton initialization.
        return TaskGatewayFactory.create(jdbc, registry.names(), properties.acquisition());
    }

    /**
     * Separates worker transactions from the handler's application transaction.
     *
     * @param gateway    queue operations bound to the application's data source
     * @param registry   local task definitions and payload codecs
     * @param properties validated worker settings
     * @return the store used to register, claim and confirm work
     */
    @Bean
    TaskStore chronelTaskStore(
            @Lazy final TaskGateway gateway,
            final TaskRegistry registry,
            final ChronelProperties properties
    ) {
        return new TaskStore(gateway, registry, properties);
    }

    /**
     * Shares a single pending wake-up across local submissions.
     *
     * @return the notification channel for this application
     */
    @Bean
    PollSignal chronelPollSignal() {
        return new PollSignal();
    }

    /**
     * Exposes the transactional submission and control API even on producer-only nodes.
     *
     * @param gateway    queue operations bound to the application's data source
     * @param registry   local task definitions and payload codecs
     * @param properties validated worker settings
     * @param signal     local notification shared by producers and the polling loop
     * @return the application-facing scheduler
     */
    @Bean
    ChronelScheduler chronelScheduler(
            @Lazy final TaskGateway gateway,
            final TaskRegistry registry,
            final ChronelProperties properties,
            final PollSignal signal
    ) {
        return new ChronelScheduler(gateway, registry, properties, signal);
    }

    /**
     * Coordinates application closure with the local worker.
     *
     * @param context Spring context that owns the worker
     * @param worker  worker whose admission must stop before context closure
     * @return the graceful shutdown entry point
     */
    @Bean
    @ConditionalOnProperty(name = "chronel.worker-enabled", matchIfMissing = true)
    ChronelShutdown chronelShutdown(final ConfigurableApplicationContext context, final TaskWorker worker) {
        return new ChronelShutdown(context, worker);
    }

    /**
     * Wires the worker only when local execution is enabled.
     *
     * @param store      worker transaction boundary
     * @param registry   local task definitions and payload codecs
     * @param properties validated worker settings
     * @param signal     local notification shared by producers and the polling loop
     * @param beans      application bean factory
     * @param metrics    optional meter provider with a no-op fallback
     * @return the lifecycle managed by Spring
     */
    @Bean
    @ConditionalOnProperty(name = "chronel.worker-enabled", matchIfMissing = true)
    TaskWorker chronelTaskWorker(
            final TaskStore store,
            final TaskRegistry registry,
            final ChronelProperties properties,
            final PollSignal signal,
            final ConfigurableListableBeanFactory beans,
            final ObjectProvider<ChronelMetrics> metrics
    ) {
        return new TaskWorker(
                store,
                registry,
                properties,
                signal,
                beans,
                metrics.getIfAvailable(() -> NoOpChronelMetrics.INSTANCE)
        );
    }
}
