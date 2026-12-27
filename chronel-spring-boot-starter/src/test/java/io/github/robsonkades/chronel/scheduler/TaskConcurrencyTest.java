package io.github.robsonkades.chronel.scheduler;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import example.HostApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = {HostApplication.class, TaskConcurrencyTest.Jobs.class}, properties = {"chronel.worker-enabled=true", "chronel.workers=8", "chronel.batch-size=8"})
@DisplayName("Per-task concurrency on virtual threads")
class TaskConcurrencyTest {
    record Extraction(int number) {
    }

    record ImportRequest(boolean fail) {
    }

    static class Jobs {
        final BlockingQueue<Boolean> starts = new LinkedBlockingQueue<>();
        final Semaphore permits = new Semaphore(0);
        final BlockingQueue<ImportRequest> imports = new LinkedBlockingQueue<>();

        @ChronelTask(value = "import", maxConcurrency = 1)
        public void load(final ImportRequest request) {
            if (request.fail()) {
                throw new IllegalStateException("Deliberate import failure");
            }
            imports.add(request);
        }

        @ChronelTask(value = "extract", maxConcurrency = 5)
        public void extract(final Extraction input) throws InterruptedException {
            starts.add(Thread.currentThread().isVirtual());
            if (!permits.tryAcquire(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Extraction was never released");
            }
        }
    }

    @Test
    @DisplayName("Reserves only five extractions from a larger batch and keeps unrelated jobs moving")
    void limitsReservationsBeforeDispatch(
            @Autowired final TaskWorker worker,
            @Autowired final ChronelScheduler scheduler,
            @Autowired final Jobs jobs,
            @Autowired final BlockingQueue<HostApplication.Invoice> deliveries,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        worker.stop();
        try {
            for (int i = 0; i < 7; i++) {
                scheduler.enqueue(new Extraction(i));
            }
        } finally {
            worker.start();
        }
        try {
            for (int i = 0; i < 5; i++) {
                assertThat(jobs.starts.poll(5, TimeUnit.SECONDS)).isTrue();
            }
            final var invoice = new HostApplication.Invoice(42);
            scheduler.enqueue(invoice);
            assertThat(deliveries.poll(5, TimeUnit.SECONDS)).isEqualTo(invoice);
            assertThat(pending(jdbc)).isEqualTo(2);
            jobs.permits.release();
            assertThat(jobs.starts.poll(5, TimeUnit.SECONDS)).isTrue();
            assertThat(pending(jdbc)).isOne();
        } finally {
            jobs.permits.release(7);
        }
        await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                "select count(*) from chronel_task where task_name='extract'",
                Integer.class
        )).isZero());
    }

    @Test
    @DisplayName("Returns the only slot after a failure while the failed request waits for retry")
    void releasesAfterFailure(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final Jobs jobs,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        final var failed = scheduler.enqueue(new ImportRequest(true));
        await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                "select consecutive_failures from chronel_task where task_id=?", Integer.class, failed.id()
        )).isOne());
        final var next = new ImportRequest(false);
        scheduler.enqueue(next);
        assertThat(jobs.imports.poll(5, TimeUnit.SECONDS)).isEqualTo(next);
        scheduler.pause(failed);
    }

    private int pending(final JdbcTemplate jdbc) {
        return jdbc.queryForObject(
                "select count(*) from chronel_task where task_name='extract' and not picked and version=0",
                Integer.class
        );
    }
}
