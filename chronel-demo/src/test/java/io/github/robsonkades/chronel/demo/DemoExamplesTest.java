package io.github.robsonkades.chronel.demo;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import io.github.robsonkades.chronel.demo.examples.enqueue.InvoiceDelivery;
import io.github.robsonkades.chronel.demo.examples.recurring.CustomerStatements;
import io.github.robsonkades.chronel.scheduler.TaskKey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.profiles.active=pools", "server.address=127.0.0.1", "spring.datasource.url=jdbc:h2:mem:examples"})
@DirtiesContext
@DisplayName("Scheduling examples over HTTP")
class DemoExamplesTest {
    record Delivery(long invoiceNumber, long customerId, BigDecimal amount, Instant deliveredAt) {
    }

    record Statement(long customerId, BigDecimal outstanding) {
    }

    record Difference(long number, BigDecimal outstanding) {
    }

    record Report(List<Difference> differences) {
    }

    record Hold(UUID id, String seat, Instant expiresAt) {
    }

    @Autowired
    private JdbcTemplate jdbc;

    private RestClient api;

    @BeforeEach
    void connect(@LocalServerPort final int port) {
        api = RestClient.create("http://127.0.0.1:" + port);
    }

    @DisplayName("Repeating startup reuses the sample delivery and customer schedules")
    @Test
    void reuseStoredExamples(
            @Autowired final InvoiceDelivery invoices,
            @Autowired final CustomerStatements customers,
            @Autowired final ApplicationArguments arguments
    ) {
        final var keys = customers.schedules();
        invoices.run(arguments);
        customers.run(arguments);

        assertThat(customers.schedules()).hasSize(3).isEqualTo(keys);
        assertThat(jdbc.queryForObject("select count(*) from chronel_task where task_name = 'customer-invoice'", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from demo_delivery where access_key = 'demo-now'", Integer.class))
                .isOne();
    }

    @DisplayName("Returns a task key that locates the delivered invoice in the local mailbox")
    @Test
    void deliverInvoice() {
        final var response = api.post().uri("/invoices/1001/send").retrieve().toEntity(TaskKey.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        final var key = response.getBody();
        assertThat(key).isNotNull();
        assertThat(key.name()).isEqualTo("send-invoice");

        await().untilAsserted(() -> {
            final var delivery = api.get().uri("/deliveries/{id}", key.id()).retrieve().body(Delivery.class);
            assertThat(delivery).isNotNull();
            assertThat(delivery.deliveredAt()).isNotNull();
            assertThat(delivery.invoiceNumber()).isEqualTo(1001);
            assertThat(delivery.customerId()).isEqualTo(123);
            assertThat(delivery.amount()).isEqualByComparingTo("120.00");
        });
    }

    @DisplayName("Rejects delivery of a missing invoice without creating a mailbox entry")
    @Test
    void rejectMissingInvoice() {
        assertThatThrownBy(() -> api.post().uri("/invoices/9999/send").retrieve().toBodilessEntity()).isInstanceOf(HttpClientErrorException.NotFound.class);
        assertThat(jdbc.queryForObject("select count(*) from demo_delivery where invoice_number = 9999", Integer.class)).isZero();
    }

    @DisplayName("Computes the outstanding balance for one customer across paid and unpaid invoices")
    @Test
    void customerStatement() {
        jdbc.update("update chronel_task set execution_time = ? where task_name = 'customer-invoice' and not picked", Instant.EPOCH);
        await().untilAsserted(() -> {
            final var statement = api.get().uri("/jobs/customers/123/statement").retrieve().body(Statement.class);
            assertThat(statement).isNotNull();
            assertThat(statement.customerId()).isEqualTo(123);
            assertThat(statement.outstanding()).isEqualByComparingTo("175.50");
        });
    }

    @DisplayName("Removes a settled invoice from the next reconciliation and keeps other balances open")
    @Test
    void reconcilePayment() {
        final var unpaid = new Difference(1004, new BigDecimal("175.50"));
        await().untilAsserted(() -> assertThat(differences()).containsExactly(new Difference(1002, new BigDecimal("50.00")), unpaid));

        api.post().uri("/invoices/1002/settle").retrieve().toBodilessEntity();

        await().untilAsserted(() -> assertThat(differences()).containsExactly(unpaid));
    }

    private List<Difference> differences() {
        final var report = api.get().uri("/reconciliation").retrieve().body(Report.class);
        return report == null ? List.of() : report.differences();
    }

    @DisplayName("Exports only first-quarter invoices in a downloadable CSV")
    @Test
    void exportFirstQuarter() {
        await().untilAsserted(() -> {
            final var csv = api.get().uri("/exports/1.csv").retrieve().toEntity(String.class);
            assertThat(csv.getHeaders().getContentDisposition().getFilename()).isEqualTo("invoices-2025-Q1.csv");
            assertThat(csv.getBody()).isEqualTo("invoice,customer,issued_on,amount\r\n1001,123,2025-01-15,120.00\r\n1002,456,2025-03-20,250.00\r\n");
        });
    }

    @DisplayName("Fixed-delay cleanup deletes old deliveries and keeps recent mail")
    @Test
    void removeOldDeliveries() {
        jdbc.update("""
                insert into demo_delivery (id, access_key, invoice_number, delivered_at) values
                    ('old', 'old-mail', 1001, current_timestamp - interval '2' day),
                    ('recent', 'new-mail', 1001, current_timestamp)
                """);
        jdbc.update("update chronel_task set execution_time = ? where task_name = 'cleanup-mailbox'", Instant.EPOCH);

        await().untilAsserted(() -> assertThat(jdbc.queryForList("select id from demo_delivery where id in ('old', 'recent')", String.class)).containsExactly("recent"));
    }

    @DisplayName("Only one customer can hold a seat and expiry releases it for another booking")
    @Test
    void releaseUnconfirmedSeat() {
        final var hold = reserve("A1");
        assertThatThrownBy(() -> reserve("A1")).isInstanceOf(HttpClientErrorException.Conflict.class);

        runExpiration(hold);
        assertThat(availableSeats()).contains("A1");
        assertThat(reserve("A1").id()).isNotEqualTo(hold.id());
        assertThatThrownBy(() -> confirm(hold)).isInstanceOf(HttpClientErrorException.Conflict.class);
    }

    @DisplayName("Keeps a confirmed seat unavailable when its expiration task runs")
    @Test
    void preserveConfirmedSeat() {
        final var hold = reserve("A2");
        confirm(hold);

        runExpiration(hold);

        assertThat(availableSeats()).doesNotContain("A2");
        assertThatThrownBy(() -> reserve("A2")).isInstanceOf(HttpClientErrorException.Conflict.class);
    }

    private String[] availableSeats() {
        final var seats = api.get().uri("/seats").retrieve().body(String[].class);
        assertThat(seats).isNotNull();
        return seats;
    }

    private Hold reserve(final String seat) {
        final var hold = api.post().uri("/seats/{seat}/hold", seat).retrieve().body(Hold.class);
        assertThat(hold).isNotNull();
        assertThat(hold.seat()).isEqualTo(seat);
        return hold;
    }

    private void confirm(final Hold hold) {
        api.post().uri("/holds/{id}/confirm", hold.id()).retrieve().toBodilessEntity();
    }

    private void runExpiration(final Hold hold) {
        // Advance this task only, keeping the real worker, payload decoding and transaction.
        final var id = hold.id().toString();
        assertThat(jdbc.update("update chronel_task set execution_time = ? where task_name = 'expire-hold' and task_id = ?", Instant.EPOCH, id)).isOne();
        await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                "select count(*) from chronel_task where task_name = 'expire-hold' and task_id = ?",
                Integer.class,
                id
        )).isZero());
    }
}
