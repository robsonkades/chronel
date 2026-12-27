package io.github.robsonkades.chronel.scheduler;

import java.util.ArrayList;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import example.HostApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;
import io.github.robsonkades.chronel.scheduler.internal.worker.PollSignal;
import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = {HostApplication.class, TaskConcurrencyTest.Jobs.class}, properties = {"chronel.worker-enabled=false", "chronel.workers=2"})
@DisplayName("Task limits across workers in one Spring context")
class SharedConcurrencyTest {
    @Test
    @DisplayName("Four independent workers with two slots each share five extraction slots")
    void sharesLimitAcrossPollers(
            @Autowired final TaskStore store,
            @Autowired final TaskRegistry registry,
            @Autowired final ChronelProperties properties,
            @Autowired final ConfigurableListableBeanFactory beans,
            @Autowired final ChronelScheduler scheduler,
            @Autowired final TaskConcurrencyTest.Jobs jobs,
            @Autowired final BlockingQueue<HostApplication.Invoice> deliveries,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        for (int i = 0; i < 8; i++) {
            scheduler.enqueue(new TaskConcurrencyTest.Extraction(i));
        }
        final var workers = new ArrayList<TaskWorker>();
        try {
            for (int i = 0; i < 4; i++) {
                final var worker = new TaskWorker(
                        store,
                        registry,
                        properties,
                        new PollSignal(),
                        beans,
                        NoOpChronelMetrics.INSTANCE
                );
                workers.add(worker);
                worker.start();
            }
            for (int i = 0; i < 5; i++) {
                assertThat(jobs.starts.poll(5, TimeUnit.SECONDS)).isTrue();
            }
            final var invoice = new HostApplication.Invoice(17);
            scheduler.enqueue(invoice);
            assertThat(deliveries.poll(5, TimeUnit.SECONDS)).isEqualTo(invoice);
            assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where task_name='extract' and not picked and version=0",
                    Integer.class
            )).isEqualTo(3);
            jobs.permits.release();
            assertThat(jobs.starts.poll(5, TimeUnit.SECONDS)).isTrue();
            assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where task_name='extract' and picked",
                    Integer.class
            )).isEqualTo(5);
            jobs.permits.release(7);
            await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where task_name='extract'",
                    Integer.class
            )).isZero());
        } finally {
            jobs.permits.release(8);
            workers.forEach(TaskWorker::stop);
        }
    }
}
