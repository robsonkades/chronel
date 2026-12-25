package io.github.robsonkades.chronel.scheduler;

import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import example.HostApplication.Invoice;
import example.HostApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = HostApplication.class, properties = "chronel.worker-enabled=true")
@DisplayName("Spring Boot worker startup")
class TaskWorkerTest {
    @DisplayName("Starts the worker and delivers the input to the typed handler")
    @Test
    void bootStartsTheWorkerAndRunsTheTypedHandler(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final Task.OneTime<Invoice> invoice,
            @Autowired final BlockingQueue<Invoice> deliveries,
            @Autowired final JdbcTemplate jdbc
    ) throws InterruptedException {
        final var sent = new Invoice(42);
        scheduler.schedule(invoice, "order-42", sent, Instant.EPOCH);
        assertThat(deliveries.poll(10, TimeUnit.SECONDS)).isEqualTo(sent);
        await().untilAsserted(() -> {
            final var names = jdbc.queryForList("select task_name from chronel_task", String.class);
            assertThat(names).containsExactly("daily");
        });
    }
}
