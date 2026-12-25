package io.github.robsonkades.chronel.demo;

import java.time.Instant;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.profiles.active=retry",
                "server.address=127.0.0.1",
                "spring.datasource.url=jdbc:h2:mem:retry-example",
                "chronel.retry-delay=100ms"
        }
)
@DirtiesContext
@DisplayName("Retry and recovery example")
class RetryExampleTest {
    record Receipt(int attempts, @Nullable Instant issuedAt) {
    }

    @DisplayName("Pauses after three failed attempts and issues the receipt once payment arrives and the task resumes")
    @Test
    void resumeAfterPayment(@LocalServerPort final int port, @Autowired final JdbcTemplate jdbc) {
        final var api = RestClient.create("http://127.0.0.1:" + port);
        await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                "select count(*) from chronel_task where task_name = 'issue-receipt' and paused", Integer.class
        )).isOne());
        assertThat(api.get().uri("/receipts/1002").retrieve().body(Receipt.class)).isEqualTo(new Receipt(3, null));

        api.post().uri("/invoices/1002/settle").retrieve().toBodilessEntity();
        api.post().uri("/receipts/1002/resume").retrieve().toBodilessEntity();

        await().untilAsserted(() -> {
            final var receipt = api.get().uri("/receipts/1002").retrieve().body(Receipt.class);
            assertThat(receipt).isNotNull();
            assertThat(receipt.attempts()).isEqualTo(4);
            assertThat(receipt.issuedAt()).isNotNull();
        });
    }
}
