package io.github.robsonkades.chronel.demo;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import io.github.robsonkades.chronel.scheduler.TaskKey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.profiles.active=virtual", "server.address=127.0.0.1"}
)
@DirtiesContext
@DisplayName("Invoice scheduling API")
class JobControllerTest {
    @Autowired
    private JdbcTemplate jdbc;

    private RestClient jobs;

    @BeforeEach
    void connect(@LocalServerPort final int port) {
        jobs = RestClient.create("http://127.0.0.1:" + port + "/jobs");
    }

    @DisplayName("Exposes execution metrics through Actuator and Prometheus")
    @Test
    void exposesExecutionMetricsThroughActuatorAndPrometheus(@LocalServerPort final int port) {
        final var actuator = RestClient.create("http://127.0.0.1:" + port + "/actuator");
        await().untilAsserted(() -> assertThat(actuator.get().uri("/metrics").retrieve().body(String.class))
                .contains("chronel.tasks.execution").doesNotContain("chronel.tasks.pending"));
        assertThat(actuator.get().uri("/metrics/chronel.tasks.execution").retrieve().body(String.class))
                .contains("scheduler", "outcome", "task");
        assertThat(actuator.get().uri("/prometheus").retrieve().body(String.class))
                .contains("chronel_tasks_execution_seconds_count", "chronel_pool_capacity", "chronel_tasks_recovered_total");
    }

    @DisplayName("Schedules an invoice 30 seconds ahead and returns its key")
    @Test
    void schedulesAnInvoiceThirtySecondsAheadAndReturnsItsKey(@Autowired final ObjectMapper mapper) {
        final var delay = Duration.ofSeconds(30);
        final var earliest = Instant.now().plus(delay);
        final var response = jobs.get().retrieve().body(String.class);
        final var latest = Instant.now().plus(delay);

        final var key = jdbc.queryForObject("""
                select task_id from chronel_task
                where task_name = 'send-invoice' and execution_time between ? and ?
                """, (row, index) -> new TaskKey("send-invoice", row.getString("task_id")), earliest, latest);
        assertThat(key).isNotNull();
        assertThat(response).isEqualTo(key.toString());

        final var payload = jdbc.queryForObject(
                "select payload from chronel_task where task_name = ? and task_id = ?",
                String.class, key.name(), key.id()
        );
        assertThat(payload).isNotNull();
        final var json = mapper.readTree(payload);
        assertThat(json.size()).isOne();
        final var accessKey = json.required("accesskey").asString();
        assertThat(UUID.fromString(accessKey).toString()).isEqualTo(accessKey);
    }

    @DisplayName("Keeps other customers' schedules active when one customer is paused")
    @Test
    void pausingOneCustomerKeepsTheOtherSchedulesActive() {
        final Map<Long, TaskKey> keys = jobs.get().uri("/customers").retrieve()
                .body(new ParameterizedTypeReference<>() {});
        assertThat(keys).isNotNull().containsOnlyKeys(123L, 456L, 789L);
        assertThat(keys.values()).doesNotHaveDuplicates().allSatisfy(key -> {
            assertThat(key.name()).isEqualTo("customer-invoice");
            assertThat(UUID.fromString(key.id()).version()).isEqualTo(7);
        });

        final var customerKey = keys.get(456L);
        assertThat(customerKey).isNotNull();
        assertThat(changeSchedule(456, "pause")).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(jdbc.queryForList("select task_id from chronel_task where paused", String.class))
                .containsExactly(customerKey.id());

        assertThat(changeSchedule(456, "resume")).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(jdbc.queryForObject("select count(*) from chronel_task where paused", Integer.class)).isZero();
    }

    @DisplayName("Returns HTTP 404 for an unknown customer")
    @ParameterizedTest(name = "POST /jobs/customers/999/{0}")
    @ValueSource(strings = {"pause", "resume"})
    void unknownCustomerReturnsNotFound(final String action) {
        assertThatThrownBy(() -> changeSchedule(999, action)).isInstanceOf(HttpClientErrorException.NotFound.class);
        assertThat(jdbc.queryForList("select task_id from chronel_task where paused", String.class)).isEmpty();
    }

    private HttpStatusCode changeSchedule(final long customerId, final String action) {
        return jobs.post().uri("/customers/{id}/{action}", customerId, action)
                .retrieve().toBodilessEntity().getStatusCode();
    }
}
