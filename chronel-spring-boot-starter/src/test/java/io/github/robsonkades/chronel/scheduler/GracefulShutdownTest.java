package io.github.robsonkades.chronel.scheduler;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import example.HostApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@DisplayName("Graceful shutdown")
class GracefulShutdownTest {
    record Work(int id) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Jobs {
        final CountDownLatch running = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();

        @Bean
        Task.OneTime<Work> slow() {
            return new Task.OneTime<>(
                    "slow", Work.class, job -> {
                calls.incrementAndGet();
                running.countDown();
                if (!finish.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Handler was not released");
                }
            }
            );
        }
    }

    @DisplayName("Stops accepting tasks when the context closes and renews leases until commit")
    @Test
    void contextCloseStopsAdmissionBeforeLifecycleStopAndRenewsUntilCommit(@TempDir final Path dir) throws Exception {
        final var url = "jdbc:h2:file:" + dir.resolve("shutdown").toAbsolutePath();
        final var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        try (var app = new SpringApplication(HostApplication.class, Jobs.class).run(
                "--spring.datasource.url=" + url,
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.sql.init.mode=always",
                "--chronel.worker-enabled=true",
                "--chronel.workers=2",
                "--chronel.heartbeat-interval=50ms",
                "--chronel.lease-duration=2s",
                "--chronel.poll-interval=10ms"
        ); var closer = Executors.newSingleThreadExecutor()) {
            final var jobs = app.getBean(Jobs.class);
            final var scheduler = app.getBean(ChronelScheduler.class);
            final var worker = app.getBean(TaskWorker.class);
            final var closing = new CountDownLatch(1);
            final var continueClose = new CountDownLatch(1);
            app.addApplicationListener((ApplicationListener<ContextClosedEvent>) event -> {
                closing.countDown();
                try {
                    continueClose.await(10, TimeUnit.SECONDS);
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });

            final var active = scheduler.enqueue(new Work(1));
            assertThat(jobs.running.await(5, TimeUnit.SECONDS)).isTrue();
            final var closed = closer.submit(app::close);
            final TaskKey pending;
            try {
                assertThat(closing.await(5, TimeUnit.SECONDS)).isTrue();
                pending = scheduler.enqueue(new Work(2));
                awaitTwoRenewals(db, active);
                continueClose.countDown();
                await().atMost(Duration.ofSeconds(3)).until(() -> !worker.isRunning());
                awaitTwoRenewals(db, active);
                assertThat(jobs.calls.get()).isOne();
                assertThat(closed.isDone()).isFalse();
            } finally {
                continueClose.countDown();
                jobs.finish.countDown();
            }
            closed.get(5, TimeUnit.SECONDS);
            assertThat(db.queryForObject(
                    "select count(*) from chronel_task where task_id=?",
                    Integer.class,
                    active.id()
            )).isZero();
            assertThat(db.queryForObject(
                    "select count(*) from chronel_task where task_id=? and not picked" + " and version=0",
                    Integer.class,
                    pending.id()
            )).isOne();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ClosingJobs implements DisposableBean {
        final CountDownLatch proceed = new CountDownLatch(1);
        final CountDownLatch returned = new CountDownLatch(1);
        final CountDownLatch destroyed = new CountDownLatch(1);

        @Bean
        Task.OneTime<Work> closeFromHandler(
                final ChronelShutdown shutdown,
                final ConfigurableApplicationContext context
        ) {
            return new Task.OneTime<>(
                    "close", Work.class, job -> {
                if (!proceed.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Handler was not released");
                }
                if (job.id() == 1) {
                    shutdown.request();
                    shutdown.request();
                } else {
                    context.close();
                }
                returned.countDown();
            }
            );
        }

        @Override
        public void destroy() {
            destroyed.countDown();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class HostPool {
        @Bean(destroyMethod = "shutdown")
        ScheduledExecutorService taskScheduler() {
            return Executors.newSingleThreadScheduledExecutor();
        }
    }

    @DisplayName("Allows a handler to request shutdown and still commit its result")
    @ParameterizedTest(name = "use application scheduler = {0}")
    @ValueSource(booleans = {false, true})
    void handlerCanRequestShutdownAndStillCommit(final boolean useHostPool, @TempDir final Path dir) throws Exception {
        final var url = "jdbc:h2:file:" + dir.resolve("requested").toAbsolutePath();
        final var spring = new SpringApplication(HostApplication.class, ClosingJobs.class);
        if (useHostPool) {
            spring.addPrimarySources(java.util.List.of(HostPool.class));
        }
        try (var app = spring.run(
                "--spring.datasource.url=" + url,
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.sql.init.mode=always",
                "--chronel.worker-enabled=true",
                "--chronel.workers=1"
        )) {
            final var jobs = app.getBean(ClosingJobs.class);
            final var scheduler = app.getBean(ChronelScheduler.class);
            final var first = scheduler.enqueue(new Work(1));
            final var pending = scheduler.enqueue(new Work(1));
            jobs.proceed.countDown();
            assertThat(jobs.returned.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(jobs.destroyed.await(5, TimeUnit.SECONDS)).isTrue();
            final var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
            assertThat(db.queryForObject(
                    "select count(*) from chronel_task where task_id=?",
                    Integer.class,
                    first.id()
            )).isZero();
            assertThat(db.queryForObject(
                    "select count(*) from chronel_task where task_id=? and version=0",
                    Integer.class,
                    pending.id()
            )).isOne();
        }
    }

    @DisplayName("Lets a handler close its own context without waiting for itself or acknowledging the task early")
    @Test
    void inlineContextCloseDoesNotJoinItsOwnHandlerOrAcknowledgeItEarly(@TempDir final Path dir) throws Exception {
        final var url = "jdbc:h2:file:" + dir.resolve("inline").toAbsolutePath();
        final var app = new SpringApplication(HostApplication.class, ClosingJobs.class).run(
                "--spring.datasource.url=" + url,
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.sql.init.mode=always",
                "--chronel.worker-enabled=true"
        );
        final var jobs = app.getBean(ClosingJobs.class);
        final var key = app.getBean(ChronelScheduler.class).enqueue(new Work(2));
        jobs.proceed.countDown();
        assertThat(jobs.returned.await(5, TimeUnit.SECONDS)).isTrue();
        final var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        assertThat(db.queryForObject(
                "select count(*) from chronel_task where task_id=? and picked",
                Integer.class,
                key.id()
        )).isOne();
    }

    private void awaitTwoRenewals(final JdbcTemplate db, final TaskKey key) {
        final var query = "select version from chronel_task where task_id=? and picked";
        final var version = db.queryForObject(query, Long.class, key.id());
        assertThat(version).isNotNull();
        await()
                .atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(db.queryForObject(query, Long.class, key.id())).isGreaterThanOrEqualTo(
                        version + 2));
    }
}
