package io.github.robsonkades.chronel.scheduler;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import javax.sql.DataSource;

import example.HostApplication;
import example.HostApplication.Invoice;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Task persistence across restarts")
class RestartTest {
    @DisplayName("Acquires tasks through JDBC and completes them individually by default")
    @Test
    void defaultAcquisitionUsesJdbcWithoutAnEntityManager() {
        try (var app = SpringApplication.run(HostApplication.class, "--chronel.worker-enabled=false")) {
            final var properties = app.getBean(ChronelProperties.class);
            assertThat(properties.acquisition()).isEqualTo(ChronelProperties.Acquisition.AUTO);
            assertThat(properties.batchCompletions()).isFalse();
            assertThat(app.containsBean("entityManagerFactory")).isFalse();
            final var scheduler = app.getBean(ChronelScheduler.class);
            final var store = app.getBean(TaskStore.class);
            final var key = scheduler.schedule(new Invoice(7), "invoice-7", Instant.EPOCH);
            final var claim = store.acquire(UUID.randomUUID()).orElseThrow();
            assertThat(claim.key()).isEqualTo(key);
            assertThat(store.complete(claim, true)).isTrue();
        }
    }

    @DisplayName("Delivers an invoice committed by a previous application instance")
    @Test
    void aFreshApplicationRecoversCommittedWorkFromTheSameDatabase(@TempDir final Path directory) throws Exception {
        final var url = "jdbc:h2:file:" + directory.resolve("scheduler").toAbsolutePath();
        final TaskKey key;
        try (var producer = start(url, "always")) {
            final var scheduler = producer.getBean(ChronelScheduler.class);
            final var definitions = producer.getBean(HostApplication.class);
            final var invoice = definitions.invoice(definitions.deliveries());
            key = scheduler.schedule(invoice, "durable", new Invoice(18), Instant.EPOCH);
        }
        try (var consumer = start(url, "never")) {
            final var store = consumer.getBean(TaskStore.class);
            final var claim = store.acquire(UUID.randomUUID()).orElseThrow();
            assertThat(claim.key()).isEqualTo(key);
            consumer.getBean(TaskRegistry.class).execute(claim);
            assertThat(consumer.getBean(HostApplication.class).deliveries()).containsExactly(new Invoice(18));
            assertThat(store.complete(claim, true)).isTrue();
            final var jdbc = consumer.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("select count(*) from chronel_task", Integer.class)).isZero();
        }
    }

    @DisplayName("Preserves pending one-time tasks and static schedules during migration")
    @Test
    void migrationPreservesPendingOneTimeWorkAndStaticSchedules(@TempDir final Path directory) {
        final var url = "jdbc:h2:file:" + directory.resolve("upgrade").toAbsolutePath();
        try (var app = start(url, "always")) {
            final var jdbc = app.getBean(JdbcTemplate.class);
            final var scheduler = app.getBean(ChronelScheduler.class);
            final var store = app.getBean(TaskStore.class);
            final var once = scheduler.enqueue(new Invoice(42));
            store.register(app.getBean(Task.Recurring.class));
            jdbc.execute("alter table chronel_task drop column recurrence");
            final var migration = new ClassPathResource("io/github/robsonkades/chronel/scheduler/schema-h2.sql");
            final var installer = new ResourceDatabasePopulator(migration);
            installer.execute(app.getBean(DataSource.class));
            installer.execute(app.getBean(DataSource.class));
            assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where recurrence is null",
                    Integer.class
            )).isEqualTo(2);
            final var claim = store.acquire(UUID.randomUUID()).orElseThrow();
            assertThat(claim.key()).isEqualTo(once);
            assertThat(store.complete(claim, true)).isTrue();
            assertThat(store.exists(once)).isFalse();
            assertThat(store.exists(new TaskKey("daily", "recurring"))).isTrue();
        }
    }

    @DisplayName("Restores the recurring task's payload, cron expression, and time zone")
    @Test
    void aFreshWorkerRestoresThePayloadCronAndZone(@TempDir final Path directory) throws Exception {
        final var url = "jdbc:h2:file:" + directory.resolve("recurring").toAbsolutePath();
        final var cron = Schedule.cron("0 0 9 L * ?", ZoneId.of("America/Sao_Paulo"));
        final TaskKey key;
        try (var producer = start(url, "always")) {
            key = producer.getBean(ChronelScheduler.class).scheduleRecurring(new Invoice(23), cron);
        }
        try (var consumer = start(url, "never")) {
            final var jdbc = consumer.getBean(JdbcTemplate.class);
            jdbc.update("update chronel_task set execution_time=?", Instant.EPOCH);
            final var store = consumer.getBean(TaskStore.class);
            final var claim = store.acquire(UUID.randomUUID()).orElseThrow();
            assertThat(claim.key()).isEqualTo(key);
            consumer.getBean(TaskRegistry.class).execute(claim);
            assertThat(consumer.getBean(HostApplication.class).deliveries()).containsExactly(new Invoice(23));
            assertThat(store.complete(claim, true)).isTrue();
            final var completed = jdbc.queryForObject("select last_success from chronel_task", Instant.class);
            assertThat(completed).isNotNull();
            assertThat(jdbc.queryForObject(
                    "select scheduled_time from chronel_task",
                    Instant.class
            )).isEqualTo(cron.next(completed, completed));
        }
    }

    private ConfigurableApplicationContext start(final String url, final String initialization) {
        return SpringApplication.run(
                HostApplication.class,
                "--spring.datasource.url=" + url,
                "--spring.sql.init.mode=" + initialization,
                "--chronel.worker-enabled=false"
        );
    }
}
