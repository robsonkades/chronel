package io.github.robsonkades.chronel.scheduler;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import example.HostApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = {HostApplication.class, TaskWorkerCapacityQualityTest.Definitions.class}, properties = {"spring.datasource.url=jdbc:h2:mem:chronel-quality-capacity", "chronel.worker-enabled=true", "chronel.poll-interval=1m", "chronel.workers=3", "chronel.batch-size=2"})
@DisplayName("Worker capacity under load")
class TaskWorkerCapacityQualityTest {
    private static final int TASKS = 18;
    private static final int CAPACITY = 3;

    @DisplayName("Fills all available slots without claiming extra tasks or processing any input twice")
    @Test
    void aBacklogFillsEverySlotWithoutClaimingExtraRowsOrRunningAnInputTwice(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final Task.OneTime<Integer> task,
            @Autowired final HandlerGate gate,
            @Autowired final TransactionTemplate transactions,
            @Autowired final JdbcTemplate jdbc
    ) throws InterruptedException {
        transactions.executeWithoutResult(_ -> {
            for (int id = 0; id < TASKS; id++) {
                scheduler.schedule(task, "task-" + id, id, Instant.EPOCH);
            }
        });

        final Set<Integer> started = new HashSet<>();
        try {
            // Keep all but one handler blocked so every refill has exactly one free slot.
            for (int count = 1; count <= TASKS; count++) {
                final var id = gate.starts.poll(10, TimeUnit.SECONDS);
                assertThat(id).as("handler start %d", count).isNotNull().isBetween(0, TASKS - 1);
                assertThat(started.add(id)).as("unique input %d", id).isTrue();
                if (count >= CAPACITY) {
                    final var picked = jdbc.queryForObject(
                            "select count(*) from chronel_task where picked",
                            Integer.class
                    );
                    assertThat(picked).isEqualTo(CAPACITY);
                    gate.permits.release();
                }
            }
        } finally {
            gate.permits.release(TASKS);
        }

        await().untilAsserted(() -> {
            final var pending = jdbc.queryForList(
                    "select task_id from chronel_task where task_name='gate'",
                    String.class
            );
            assertThat(pending).isEmpty();
        });
        assertThat(gate.peak.get()).isEqualTo(CAPACITY);
        assertThat(gate.starts).isEmpty();
    }

    static final class HandlerGate implements Task.Handler<Integer> {
        private final BlockingQueue<Integer> starts = new LinkedBlockingQueue<>();
        private final Semaphore permits = new Semaphore(0);
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger peak = new AtomicInteger();

        @Override
        public void run(final Integer input) throws InterruptedException {
            final var occupancy = active.incrementAndGet();
            try {
                peak.accumulateAndGet(occupancy, Math::max);
                starts.add(input);
                if (!permits.tryAcquire(20, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Test did not release the handler");
                }
            } finally {
                active.decrementAndGet();
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Definitions {
        @Bean
        HandlerGate gate() {
            return new HandlerGate();
        }

        @Bean
        Task.OneTime<Integer> gatedTask(final HandlerGate gate) {
            return new Task.OneTime<>("gate", Integer.class, gate);
        }
    }
}
