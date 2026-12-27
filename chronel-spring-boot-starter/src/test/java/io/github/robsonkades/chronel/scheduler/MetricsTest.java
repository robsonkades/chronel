package io.github.robsonkades.chronel.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import example.HostApplication;
import example.HostApplication.Invoice;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.robsonkades.chronel.scheduler.internal.metrics.ChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.metrics.DatabaseMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskGateway;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@DisplayName("Task execution and queue metrics")
class MetricsTest {
    private final ApplicationContextRunner host = new ApplicationContextRunner()
            .withUserConfiguration(HostApplication.class)
            .withPropertyValues(
                    "spring.sql.init.schema-locations=classpath:io/github/robsonkades/chronel/scheduler/schema-h2.sql",
                    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
                    "spring.data.jpa.repositories.enabled=false",
                    "chronel.poll-interval=25ms",
                    "chronel.retry-delay=50ms"
            );

    private ApplicationContextRunner monitored() {
        return host.withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
    }

    @DisplayName("Starts without Micrometer on the classpath")
    @Test
    void worksWithoutMicrometerOnTheClasspath() {
        host.withClassLoader(new FilteredClassLoader("io.micrometer.core")).run(app -> {
            assertThat(app).hasNotFailed().doesNotHaveBean(ChronelMetrics.class);
            final var invoice = new Invoice(12);
            app.getBean(ChronelScheduler.class).enqueue(invoice);
            assertThat(app.getBean(HostApplication.class).deliveries().poll(5, TimeUnit.SECONDS)).isEqualTo(invoice);
        });
    }

    @DisplayName("Disables the sampler when metrics are disabled")
    @Test
    void disablingMetricsAlsoDisablesTheSampler() {
        monitored()
                .withPropertyValues("chronel.metrics.enabled=false", "chronel.metrics.database.enabled=true")
                .run(app -> {
                    assertThat(app).doesNotHaveBean(ChronelMetrics.class).doesNotHaveBean(DatabaseMetrics.class);
                    assertThat(app.getBean(SimpleMeterRegistry.class).getMeters()).isEmpty();
                });
    }

    @DisplayName("Measures attempts and delays without identifying customers")
    @Test
    void measuresRealAttemptsAndTheirDelayWithoutIdentifyingCustomers() {
        final var first = new AtomicBoolean(true);
        final var flaky = new Task.OneTime<>(
                "flaky", Integer.class, _ -> {
            if (first.getAndSet(false)) {
                throw new IllegalStateException("Retry once");
            }
        }
        );
        monitored().withBean("flaky", Task.OneTime.class, () -> flaky).run(app -> {
            assertThat(app).doesNotHaveBean(DatabaseMetrics.class);
            final var meters = app.getBean(SimpleMeterRegistry.class);
            app.getBean(ChronelScheduler.class).schedule(flaky, "customer-123", 123, Instant.now().minusSeconds(3));
            await().untilAsserted(() -> assertThat(meters
                    .get("chronel.tasks.execution")
                    .tags("scheduler", "virtual", "task", "flaky", "outcome", "success")
                    .timer()
                    .count()).isOne());
            assertThat(meters.get("chronel.tasks.execution").tag("outcome", "failure").timer().count()).isOne();
            assertThat(meters.get("chronel.tasks.retries").counter().count()).isEqualTo(1);
            assertThat(meters.get("chronel.tasks.active").gauge().value()).isZero();
            assertThat(meters.get("chronel.acquisition.duration").timer().count()).isPositive();
            final var delay = meters.get("chronel.tasks.delay").timer();
            assertThat(delay.count()).isEqualTo(2);
            assertThat(delay.totalTime(TimeUnit.SECONDS)).isGreaterThanOrEqualTo(3);
            assertThat(meters.getMeters()).allSatisfy(meter -> assertThat(meter
                    .getId()
                    .getTags()).allSatisfy(tag -> assertThat(tag.getKey()).isIn(
                    "scheduler",
                    "task",
                    "outcome"
            )));
        });
    }

    @Test
    void reportsTimeoutOnceEvenWhenTheHandlerSwallowsTheInterrupt() {
        final var interrupted = new CountDownLatch(1);
        final var release = new CountDownLatch(1);
        final var task = new Task.OneTime<>("slow", Integer.class, _ -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (final InterruptedException ignoredByHandler) {
                interrupted.countDown();
                release.await(5, TimeUnit.SECONDS);
            }
        });
        monitored().withBean("slow", Task.OneTime.class, () -> task)
                .withPropertyValues("chronel.execution-timeouts[slow]=100ms", "chronel.max-attempts=1")
                .run(app -> {
                    final var meters = app.getBean(SimpleMeterRegistry.class);
                    final var key = app.getBean(ChronelScheduler.class).enqueue(1);
                    try {
                        assertThat(interrupted.await(3, TimeUnit.SECONDS)).isTrue();
                        await().untilAsserted(() -> assertThat(meters.get("chronel.tasks.timeouts")
                                .tag("task", "slow").counter().count()).isOne());
                    } finally {
                        release.countDown();
                    }
                    final var jdbc = app.getBean(JdbcTemplate.class);
                    await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                            "select paused from chronel_task where task_id=?", Boolean.class, key.id()
                    )).isTrue());
                    assertThat(meters.get("chronel.tasks.timeouts").tag("task", "slow").counter().count()).isOne();
                });
    }

    @DisplayName("Preserves the claim and its outcome when a meter filter fails")
    @Test
    void aBrokenMeterFilterCannotLoseAClaimOrChangeItsOutcome() {
        final var meters = new SimpleMeterRegistry();
        meters.config().meterFilter(new MeterFilter() {
            @Override
            public Meter.Id map(final Meter.Id id) {
                if (id.getName().equals("chronel.tasks.execution")) {
                    throw new IllegalStateException("Simulated registration failure");
                }
                return id;
            }
        });
        host.withBean(SimpleMeterRegistry.class, () -> meters).run(app -> {
            final var invoice = new Invoice(15);
            final var key = app.getBean(ChronelScheduler.class).enqueue(invoice);
            final var deliveries = app.getBean(HostApplication.class).deliveries();
            assertThat(deliveries.poll(5, TimeUnit.SECONDS)).isEqualTo(invoice);
            await().untilAsserted(() -> assertThat(app.getBean(TaskStore.class).exists(key)).isFalse());
            assertThat(deliveries).isEmpty();
        });
    }

    @DisplayName("Counts recovered claims only after the transaction commits")
    @Test
    void countsRecoveredClaimsAfterTheTransactionCommits() {
        monitored().run(app -> {
            final var worker = app.getBean(TaskWorker.class);
            worker.stop();
            // The fixture must be due even if the database rounds the current timestamp up.
            app.getBean(ChronelScheduler.class).schedule(new Invoice(42), Instant.EPOCH);
            final var store = app.getBean(TaskStore.class);
            final var claim = store.acquire(UUID.randomUUID()).orElseThrow();
            app
                    .getBean(JdbcTemplate.class)
                    .update(
                            "UPDATE chronel_task SET last_heartbeat=? WHERE claim_token=?",
                            Instant.EPOCH,
                            claim.token()
                    );
            worker.start();
            final var meters = app.getBean(SimpleMeterRegistry.class);
            await().untilAsserted(() -> assertThat(meters
                    .get("chronel.tasks.recovered")
                    .counter()
                    .count()).isEqualTo(1));
        });
    }

    @DisplayName("Reuses the latest snapshot across scrapes and clears it on shutdown")
    @Test
    void repeatedScrapesReuseTheSameSnapshotAndStoppingClearsIt() {
        monitored().withPropertyValues("chronel.worker-enabled=false").run(app -> {
            final var scheduler = app.getBean(ChronelScheduler.class);
            final var meters = app.getBean(SimpleMeterRegistry.class);
            final var gateway = app.getBean(TaskGateway.class);
            final var sampler = new DatabaseMetrics(meters, gateway, Duration.ofHours(1));
            final var invoice = scheduler.schedule(new Invoice(101), Instant.EPOCH);
            scheduler.schedule(new Invoice(102), Instant.now().plusSeconds(3600));
            final var paused = scheduler.enqueue(new Invoice(103));
            assertThat(scheduler.pause(paused)).isTrue();

            sampler.start();
            final var pending = meters.get("chronel.tasks.pending").gauge();
            try {
                await().untilAsserted(() -> assertThat(pending.value()).isEqualTo(2));
                assertThat(scheduler.pause(invoice)).isTrue();
                assertThat(gateway.queueCounts().pending()).isOne();

                assertThat(pending.value()).isEqualTo(2);
                assertThat(meters.get("chronel.tasks.overdue").gauge().value()).isOne();
                assertThat(meters.get("chronel.tasks.paused").gauge().value()).isOne();
            } finally {
                sampler.stop();
            }
            assertThat(pending.value()).isNaN();
        });
    }

    @DisplayName("Measures pending, overdue, and paused tasks on a producer-only instance")
    @Test
    void samplesPendingOverdueAndPausedRowsEvenOnAProducerOnlyInstance() {
        monitored()
                .withPropertyValues(
                        "chronel.worker-enabled=false",
                        "chronel.metrics.database.enabled=true",
                        "chronel.metrics.database.refresh-interval=50ms"
                )
                .run(app -> {
                    final var scheduler = app.getBean(ChronelScheduler.class);
                    final var meters = app.getBean(SimpleMeterRegistry.class);
                    final var due = scheduler.schedule(new Invoice(1), Instant.EPOCH);
                    final var claim = app.getBean(TaskStore.class).acquire(UUID.randomUUID()).orElseThrow();
                    assertThat(claim.key()).isEqualTo(due);

                    scheduler.schedule(new Invoice(2), Instant.now().plusSeconds(3600));
                    final var paused = scheduler.schedule(new Invoice(3), Instant.EPOCH);
                    assertThat(scheduler.pause(paused)).isTrue();
                    scheduler.schedule(new Invoice(4), Instant.EPOCH);

                    await().untilAsserted(() -> {
                        assertThat(meters.get("chronel.tasks.pending").gauge().value()).isEqualTo(2);
                        assertThat(meters.get("chronel.tasks.overdue").gauge().value()).isEqualTo(1);
                        assertThat(meters.get("chronel.tasks.paused").gauge().value()).isEqualTo(1);
                    });
                    assertThat(scheduler.resume(paused)).isTrue();
                    await().untilAsserted(() -> assertThat(meters
                            .get("chronel.tasks.overdue")
                            .gauge()
                            .value()).isEqualTo(2));
                });
    }
}
