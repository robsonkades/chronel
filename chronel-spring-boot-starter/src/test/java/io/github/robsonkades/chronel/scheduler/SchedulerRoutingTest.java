package io.github.robsonkades.chronel.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import example.HostApplication;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = {HostApplication.class, SchedulerRoutingTest.Pools.class}, properties = {"chronel.worker-enabled=true", "jobs.pool=finance", "chronel.poll-interval=50ms"})
@DisplayName("Routing tasks to schedulers")
class SchedulerRoutingTest {
    record Payment(int number) {
    }

    record Message(String text) {
    }

    record Refund(int number) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Pools {
        @Bean
        SimpleMeterRegistry meters() {
            return new SimpleMeterRegistry();
        }

        @Bean
        ThreadPoolTaskScheduler taskScheduler() {
            final var pool = new ThreadPoolTaskScheduler();
            pool.setThreadNamePrefix("default-");
            return pool;
        }

        @Bean
        @Qualifier("finance")
        FinancePool payments() {
            final var pool = new FinancePool();
            pool.setThreadNamePrefix("payments-");
            pool.setPoolSize(2);
            return pool;
        }

        @Bean
        Jobs jobs() {
            return new Jobs();
        }
    }

    static class FinancePool extends ThreadPoolTaskScheduler {
        final AtomicBoolean reject = new AtomicBoolean();
        final CountDownLatch rejected = new CountDownLatch(1);

        @Override
        public ScheduledFuture<?> schedule(final Runnable task, final Instant startTime) {
            if (reject.get()) {
                rejected.countDown();
                throw new RejectedExecutionException("deliberate rejection");
            }
            return super.schedule(task, startTime);
        }
    }

    static class Jobs {
        final BlockingQueue<String> starts = new LinkedBlockingQueue<>();
        final Semaphore permits = new Semaphore(0);
        final CountDownLatch stop = new CountDownLatch(1);
        final CountDownLatch releaseRefund = new CountDownLatch(1);

        @ChronelTask(value = "refund", scheduler = "payments", maxConcurrency = 1)
        public void refund(final Refund refund) throws InterruptedException {
            starts.add("refund-" + refund.number() + ":" + Thread.currentThread().getName());
            if (!releaseRefund.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Refund was never released");
            }
        }

        @ChronelTask(value = "payment", scheduler = "${jobs.pool}", maxConcurrency = 2)
        public void pay(final Payment payment) throws InterruptedException {
            starts.add(payment.number() + ":" + Thread.currentThread().getName());
            if (payment.number() == 42) {
                if (!stop.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Expected shutdown");
                }
            } else if (payment.number() > 0 && !permits.tryAcquire(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Handler was not released");
            }
        }

        @ChronelTask("message")
        public void message(final Message input) {
            starts.add(input.text() + ":" + Thread.currentThread().getName());
        }

        @ChronelScheduled(name = "report", scheduler = "payments", fixedDelay = "1h")
        public void report() {
            starts.add("report:" + Thread.currentThread().getName());
        }

        String next() throws InterruptedException {
            return starts.poll(5, TimeUnit.SECONDS);
        }
    }

    @Autowired
    private SimpleMeterRegistry meters;

    @DisplayName("Shares one refund slot across recurring and one-time work while payments use the other thread")
    @Test
    void limitsOneTaskWithinASharedPool(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final Jobs jobs,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        final var recurring = scheduler.scheduleRecurring(new Refund(1), Schedule.fixedDelay(Duration.ofHours(1)));
        try {
            jdbc.update("update chronel_task set execution_time=? where task_id=?", Instant.EPOCH, recurring.id());
            assertThat(jobs.next()).startsWith("refund-1:payments-");
            final var pending = scheduler.enqueue(new Refund(2));
            scheduler.enqueue(new Payment(0));
            assertThat(jobs.next()).startsWith("0:payments-");
            assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where task_id=? and not picked and version=0",
                    Integer.class,
                    pending.id()
            )).isOne();
        } finally {
            jobs.releaseRefund.countDown();
        }
        assertThat(jobs.next()).startsWith("refund-2:payments-");
        await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                "select count(*) from chronel_task where task_name='refund' and picked",
                Integer.class
        )).isZero());
    }

    @DisplayName("Shares capacity across aliases of a saturated pool and keeps other pools available")
    @Test
    void saturatedPoolLeavesOtherWorkAvailableAndSharesCapacityWithAliases(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final Jobs jobs,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        try {
            scheduler.enqueue(new Payment(1));
            scheduler.enqueue(new Payment(2));
            assertThat(jobs.next()).contains(":payments-");
            assertThat(jobs.next()).contains(":payments-");
            assertThat(meters.get("chronel.pool.capacity").gauges()).hasSize(2);
            assertThat(meters.get("chronel.pool.capacity").tag("scheduler", "payments").gauge().value()).isEqualTo(2);
            assertThat(meters.get("chronel.pool.active").tag("scheduler", "payments").gauge().value()).isEqualTo(2);
            assertThat(meters.get("chronel.pool.available").tag("scheduler", "payments").gauge().value()).isZero();
            assertThat(meters.get("chronel.tasks.active").tag("task", "payment").gauge().value()).isEqualTo(2);
            jdbc.update("update chronel_task set execution_time=? where task_name='report'", Instant.EPOCH);
            scheduler.enqueue(new Message("ready"));
            assertThat(jobs.next()).startsWith("ready:default-");
            assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where picked and task_name in " + "('payment','report')",
                    Integer.class
            )).isEqualTo(2);
            jobs.permits.release();
            assertThat(jobs.next()).startsWith("report:payments-");
        } finally {
            jobs.permits.release(2);
        }
        await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                "select count(*) from chronel_task where picked",
                Integer.class
        )).isZero());
    }

    @DisplayName("Releases rejected claims and preserves both the retry budget and the typed recurrence")
    @Test
    void rejectionReleasesTheClaimWithoutSpendingARetryAndTheTypedRecurrenceSurvives(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final FinancePool pool,
            @Autowired final Jobs jobs,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        final var key = scheduler.scheduleRecurring(new Payment(0), Schedule.fixedRate(Duration.ofHours(1)));
        pool.reject.set(true);
        try {
            jdbc.update("update chronel_task set execution_time=? where task_id=?", Instant.EPOCH, key.id());
            assertThat(pool.rejected.await(5, TimeUnit.SECONDS)).isTrue();
            await().pollInterval(Duration.ofMillis(5)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    """
                            select count(*) from chronel_task where task_id=? and not picked and version >= 2
                            and consecutive_failures=0 and last_failure is null
                            """, Integer.class, key.id()
            )).isOne());
        } finally {
            pool.reject.set(false);
        }
        assertThat(jobs.next()).startsWith("0:payments-");
        assertThat(meters.get("chronel.tasks.rejected").tag("task", "payment").counter().count()).isPositive();
        assertThat(meters.get("chronel.tasks.retries").tag("task", "payment").counter().count()).isZero();
        await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                """
                        select count(*) from chronel_task where task_id=? and not picked and execution_time > last_success
                        """, Integer.class, key.id()
        )).isOne());
    }

    @DisplayName("Cancels queued work on shutdown without starting the handler or consuming a retry")
    @Test
    void shutdownCancelsAQueuedHandoffWithoutStartingItOrChargingARetry(
            @Autowired final TaskWorker worker,
            @Autowired final ChronelScheduler scheduler,
            @Autowired final FinancePool pool,
            @Autowired final Jobs jobs,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        final var blocked = new CountDownLatch(2);
        final var release = new CountDownLatch(1);
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                blocked.countDown();
                return release.await(10, TimeUnit.SECONDS);
            });
        }
        try {
            assertThat(blocked.await(3, TimeUnit.SECONDS)).isTrue();
            final var key = scheduler.enqueue(new Payment(0));
            await()
                    .atMost(Duration.ofSeconds(3))
                    .until(() -> !pool.getScheduledThreadPoolExecutor().getQueue().isEmpty());
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                executor.submit(() -> worker.stop()).get(3, TimeUnit.SECONDS);
            }
            assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where task_id=? and not picked" + " and version>=2 and consecutive_failures=0 and last_failure is null",
                    Integer.class,
                    key.id()
            )).isOne();
            scheduler.pause(key);
            release.countDown();
            pool.submit(() -> {
            }).get(2, TimeUnit.SECONDS);
            assertThat(jobs.starts).isEmpty();
        } finally {
            release.countDown();
            worker.start();
        }
    }

    @DisplayName("Drains running work on shutdown without consuming a retry or closing the application pool")
    @Test
    void shutdownDrainsTheRunningJobWithoutSpendingARetryOrClosingTheHostPool(
            @Autowired final TaskWorker worker,
            @Autowired final ChronelScheduler scheduler,
            @Autowired final FinancePool pool,
            @Autowired final Jobs jobs,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        final var key = scheduler.enqueue(new Payment(42));
        try {
            assertThat(jobs.next()).startsWith("42:payments-");
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                final var stopped = executor.submit(() -> worker.stop());
                try {
                    await().atMost(Duration.ofSeconds(3)).until(() -> !worker.isRunning());
                    assertThat(stopped.isDone()).isFalse();
                    final var pending = scheduler.enqueue(new Payment(0));
                    jobs.stop.countDown();
                    stopped.get(5, TimeUnit.SECONDS);
                    assertThat(jdbc.queryForObject(
                            "select count(*) from chronel_task where task_id=? and not picked" + " and version=0",
                            Integer.class,
                            pending.id()
                    )).isOne();
                    scheduler.pause(pending);
                } finally {
                    jobs.stop.countDown();
                }
            }
            assertThat(pool.submit(() -> Thread.currentThread().getName()).get(2, TimeUnit.SECONDS)).startsWith(
                    "payments-");
            assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where task_id=?",
                    Integer.class,
                    key.id()
            )).isZero();
        } finally {
            jobs.stop.countDown();
            worker.start();
        }
    }
}
