package io.github.robsonkades.chronel.scheduler;

import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import example.HostApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = {HostApplication.class, TaskWorkerQualityTest.Definitions.class}, properties = {"spring.datasource.url=jdbc:h2:mem:chronel-quality-worker", "chronel.worker-enabled=true", "chronel.poll-interval=1m", "chronel.workers=1", "chronel.max-attempts=1"})
@DisplayName("Worker wake-up signals")
class TaskWorkerQualityTest {
    @DisplayName("Wakes the worker on commit, completion, and resume before the next scheduled poll")
    @Test
    void commitCompletionAndResumeWakeTheWorkerBeforeTheNextPeriodicPoll(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final Task.OneTime<Integer> task,
            @Autowired final ControlledHandler handler,
            @Autowired final TransactionTemplate transactions,
            @Autowired final JdbcTemplate jdbc
    ) throws InterruptedException {
        final var first = transactions.execute(_ -> {
            final var key = scheduler.schedule(task, "first", 1, Instant.EPOCH, 10);
            scheduler.schedule(task, "second", 2, Instant.EPOCH);
            return key;
        });

        try {
            assertThat(handler.nextStart()).isEqualTo(new Start(1, false));
            final var claimed = jdbc.queryForList("select task_id from chronel_task where picked", String.class);
            assertThat(claimed).containsExactly("first");
        } finally {
            handler.release.countDown();
        }

        assertThat(handler.nextStart()).isEqualTo(new Start(2, false));
        await().untilAsserted(() -> {
            final var outstanding = jdbc.queryForList(
                    "select task_id from chronel_task where task_name='probe'",
                    String.class
            );
            assertThat(outstanding).containsExactly("first");
            final var failures = jdbc.queryForObject(
                    """
                            select consecutive_failures from chronel_task
                            where task_name='probe' and paused and not picked
                            """, Integer.class
            );
            assertThat(failures).isOne();
        });

        assertThat(scheduler.resume(first)).isTrue();
        assertThat(handler.nextStart()).isEqualTo(new Start(1, false));
        await().untilAsserted(() -> {
            final var remaining = jdbc.queryForList(
                    "select task_id from chronel_task where task_name='probe'",
                    String.class
            );
            assertThat(remaining).isEmpty();
        });
        assertThat(handler.starts).isEmpty();
    }

    private record Start(int input, boolean transactionActive) {
    }

    static final class ControlledHandler implements Task.Handler<Integer> {
        private final BlockingQueue<Start> starts = new LinkedBlockingQueue<>();
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean failOnce = new AtomicBoolean(true);

        @Override
        public void run(final Integer input) throws InterruptedException {
            final var transactionActive = TransactionSynchronizationManager.isActualTransactionActive();
            starts.add(new Start(input, transactionActive));
            if (input == 1 && failOnce.compareAndSet(true, false)) {
                if (!release.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Test did not release the first handler");
                }
                throw new IllegalStateException("Simulated failure on the first attempt");
            }
        }

        Start nextStart() throws InterruptedException {
            final var start = starts.poll(10, TimeUnit.SECONDS);
            if (start == null) {
                throw new AssertionError("Timed out waiting for a worker to start");
            }
            return start;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Definitions {
        @Bean
        ControlledHandler handler() {
            return new ControlledHandler();
        }

        @Bean
        Task.OneTime<Integer> probe(final ControlledHandler handler) {
            return new Task.OneTime<>("probe", Integer.class, handler);
        }
    }
}
