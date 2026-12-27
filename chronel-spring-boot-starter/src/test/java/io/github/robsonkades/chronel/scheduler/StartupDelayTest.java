package io.github.robsonkades.chronel.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import example.HostApplication;
import example.HostApplication.Invoice;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeout;

@DisplayName("Worker startup delay")
class StartupDelayTest {
    @DisplayName("Starts immediately by default and rejects negative delays")
    @Test
    void defaultsToImmediateStartupAndRejectsNegativeDurations() {
        final var defaults = new Binder(new MapConfigurationPropertySource());
        assertThat(defaults.bindOrCreate("chronel", ChronelProperties.class).startupDelay()).isEqualTo(Duration.ZERO);

        final var invalid = new Binder(new MapConfigurationPropertySource(Map.of("chronel.startup-delay", "-1s")));
        assertThatThrownBy(() -> invalid.bindOrCreate("chronel", ChronelProperties.class))
                .hasRootCauseInstanceOf(ChronelConfigurationException.class)
                .rootCause()
                .hasMessageContaining("chronel.startup-delay");
    }

    @DisplayName("Delays both new submissions and recovery of expired claims until startup completes")
    @Test
    void submissionsCannotBypassTheDelayAndExpiredClaimsWaitForRecovery() throws InterruptedException {
        try (var app = start("1s")) {
            final var worker = app.getBean(TaskWorker.class);
            final var scheduler = app.getBean(ChronelScheduler.class);
            final var deliveries = app.getBean(HostApplication.class).deliveries();
            final var jdbc = app.getBean(JdbcTemplate.class);
            worker.stop();

            scheduler.schedule(new Invoice(1), "expired", Instant.EPOCH);
            final var claim = app.getBean(TaskStore.class).acquire(UUID.randomUUID()).orElseThrow();
            jdbc.update(
                    "update chronel_task set last_heartbeat = ? where claim_token = ?",
                    Instant.EPOCH,
                    claim.token()
            );

            final var started = System.nanoTime();
            worker.start();
            scheduler.enqueue(new Invoice(2));
            assertThat(deliveries.poll(200, TimeUnit.MILLISECONDS)).isNull();
            final var failures = "select consecutive_failures from chronel_task where task_id = 'expired'";
            assertThat(jdbc.queryForObject(failures, Integer.class)).isZero();

            assertThat(deliveries.poll(5, TimeUnit.SECONDS)).isEqualTo(new Invoice(2));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofSeconds(1));
            await().untilAsserted(() -> assertThat(jdbc.queryForObject(failures, Integer.class)).isOne());
        }
    }

    @DisplayName("Leaves tasks pending when the worker stops during the startup delay")
    @Test
    void stoppingDuringStartupCancelsTheWaitAndLeavesWorkPending() {
        try (var app = start("1h")) {
            final var worker = app.getBean(TaskWorker.class);
            final var store = app.getBean(TaskStore.class);
            assertThat(store.exists(new TaskKey("daily", "recurring"))).isTrue();
            final var key = app.getBean(ChronelScheduler.class).enqueue(new Invoice(3));

            assertTimeout(Duration.ofSeconds(2), () -> worker.stop());
            assertThat(store.acquire(UUID.randomUUID()).orElseThrow().key()).isEqualTo(key);
        }
    }

    private ConfigurableApplicationContext start(final String delay) {
        return SpringApplication.run(
                HostApplication.class,
                "--chronel.worker-enabled=true",
                "--chronel.startup-delay=" + delay,
                "--chronel.poll-interval=1m"
        );
    }
}
