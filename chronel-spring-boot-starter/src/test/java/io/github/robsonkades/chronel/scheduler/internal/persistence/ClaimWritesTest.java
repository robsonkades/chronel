package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.exception.TaskTransactionException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Batch write validation")
class ClaimWritesTest {
    private final List<Claim> claims = List.of(
            new Claim(new TaskKey("invoice", "invoice-42"), UUID.randomUUID(), "{\"number\":42}"),
            new Claim(new TaskKey("invoice", "invoice-43"), UUID.randomUUID(), "{\"number\":43}")
    );

    @DisplayName("Aborts acquisition when PostgreSQL updates only part of the batch")
    @Test
    void partialPostgresWriteAbortsTheGrant() {
        final var store = new PostgresTaskGateway(partialWrite(), Set.of("invoice"), false);
        final var worker = UUID.randomUUID();

        assertThatThrownBy(() -> store.markLockedRows(worker, claims, Instant.EPOCH)).isInstanceOf(
                DataIntegrityViolationException.class);
    }

    @DisplayName("Aborts acquisition when SQL Server skips a locked row")
    @Test
    void partialSqlServerWriteAbortsTheGrant() {
        final var jdbc = mock(JdbcTemplate.class);
        when(jdbc.batchUpdate(anyString(), any(BatchPreparedStatementSetter.class))).thenReturn(new int[]{1, 0});
        final var store = new SqlServerTaskGateway(jdbc, Set.of("invoice"));

        assertThatThrownBy(() -> store.markLockedRows(UUID.randomUUID(), claims, Instant.EPOCH)).isInstanceOf(
                DataIntegrityViolationException.class);
    }

    @DisplayName("Requires a transaction to complete tasks on SQL Server")
    @Test
    void sqlServerCompletionRequiresATransaction() {
        final var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:unbound"));
        final var store = new SqlServerTaskGateway(jdbc, Set.of("invoice"));

        assertThatThrownBy(() -> store.lockAll(claims))
                .isInstanceOf(TaskTransactionException.class)
                .hasMessageContaining("transactional DataSource");
    }

    @DisplayName("Rejects partial batch deletion on SQL Server")
    @Test
    void sqlServerRejectsPartialDeletion() {
        final var store = new SqlServerTaskGateway(partialWrite(), Set.of("invoice"));
        assertThatThrownBy(() -> store.delete(claims)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @DisplayName("Rejects partial batch rescheduling on SQL Server")
    @Test
    void sqlServerRejectsPartialRearm() {
        final var store = new SqlServerTaskGateway(partialWrite(), Set.of("invoice"));
        final var next = Instant.parse("2026-08-04T12:00:00Z");
        final var rows = claims.stream().map(claim -> new TaskGateway.Batch.Rearm(claim, next)).toList();

        assertThatThrownBy(() -> store.rearm(
                rows,
                next.minusSeconds(60)
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    // Simulate a driver that updates just one of the two locked rows.
    private static JdbcTemplate partialWrite() {
        final var jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(PreparedStatementSetter.class))).thenReturn(1);
        return jdbc;
    }

    @DisplayName("Accepts JDBC success without an exact update count")
    @Test
    void successfulBatchAllowsUnknownUpdateCounts() {
        assertThatCode(() -> JdbcTaskGateway.verifyWrites(
                new int[]{1, Statement.SUCCESS_NO_INFO},
                2
        )).doesNotThrowAnyException();
    }

    @DisplayName("Rejects failed updates and unexpected row counts")
    @ParameterizedTest(name = "affected rows = {0}")
    @ValueSource(ints = {0, 2, Statement.EXECUTE_FAILED})
    void everyClaimMustUpdateOneRow(final int affected) {
        assertThatThrownBy(() -> JdbcTaskGateway.verifyWrites(new int[]{1, affected}, 2))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("one locked row");
    }

    @DisplayName("Rejects a batch with a missing update result")
    @Test
    void missingBatchResultAbortsTheGrant() {
        assertThatThrownBy(() -> JdbcTaskGateway.verifyWrites(new int[]{1}, 2))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("Incomplete");
    }
}
