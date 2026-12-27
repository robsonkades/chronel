package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import io.github.robsonkades.chronel.scheduler.ChronelProperties.Acquisition;
import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskKeyException;
import io.github.robsonkades.chronel.scheduler.exception.TaskTransactionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Database gateway selection")
class PostgresTaskGatewayTest {
    @DisplayName("Identifies a registry by its exact set of task names regardless of order")
    @Test
    void registryIdentityDependsOnlyOnTheExactSetOfNames() {
        final var first = Membership.of(new LinkedHashSet<>(List.of("a", "b")));
        final var reversed = Membership.of(new LinkedHashSet<>(List.of("b", "a")));
        assertThat(first.id()).isEqualTo(reversed.id());
        assertThat(first.id()).isNotEqualTo(Membership.of(Set.of("ab")).id());
        assertThat(first.id()).isNotEqualTo(Membership.of(Set.of("a", "B")).id());
    }

    @DisplayName("Requires the data source to participate in the acquisition transaction")
    @Test
    void aGrantRequiresAnEnlistedDataSource() {
        final var claims = new PostgresTaskGateway(new JdbcTemplate(), Set.of("a"), true);
        assertThatThrownBy(() -> claims.acquire(UUID.randomUUID(), 2))
                .isInstanceOf(TaskTransactionException.class)
                .hasMessageContaining("transactional DataSource");
    }

    @DisplayName("Reads the entire completion batch without changing the application's row limit")
    @Test
    void aRowCapMustNotTruncateACompletionGroup() {
        final var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:rowLimit"));
        final var invoices = "select * from (values (1001), (1002)) as invoices(id) order by id";
        jdbc.setMaxRows(1);
        jdbc.setQueryTimeout(5);
        final var batch = TaskJdbc.forTaskBatches(jdbc);
        assertThat(batch.getDataSource()).isSameAs(jdbc.getDataSource());
        assertThat(batch.queryForList(invoices, Integer.class)).containsExactly(1001, 1002);
        assertThat(jdbc.queryForList(invoices, Integer.class)).containsExactly(1001);
        assertThat(batch.getQueryTimeout()).isEqualTo(5);
        assertThat(jdbc.getMaxRows()).isOne();
    }

    @DisplayName("Supports grouped completion on PostgreSQL and SQL Server")
    @Test
    void postgresAndSqlServerOfferGroupedCompletion() {
        final var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:gateway"));
        final var fallback = TaskGatewayFactory.create(jdbc, Set.of("a"), Acquisition.AUTO);
        assertThat(fallback).isInstanceOf(StandardTaskGateway.class);
        assertThat(fallback.batch()).isEmpty();
        assertThat(new MySqlTaskGateway(jdbc, Set.of("a")).batch()).isEmpty();
        assertThat(new SqlServerTaskGateway(jdbc, Set.of("a")).batch()).isPresent();
        assertThat(new PostgresTaskGateway(jdbc, Set.of("a"), true).batch()).isPresent();
        assertThat(new PostgresTaskGateway(jdbc, Set.of("a"), false).batch()).isPresent();
    }

    @DisplayName("Rejects database-specific acquisition modes on H2")
    @ParameterizedTest(name = "{0} requires {1}")
    @CsvSource({"POSTGRESQL_JOIN, PostgreSQL", "SQLSERVER_OUTPUT, SQL Server"})
    void rejectsUnsupportedDialect(final Acquisition mode, final String requiredDatabase) {
        final var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:wrongDialect"));

        assertThatThrownBy(() -> TaskGatewayFactory.create(jdbc, Set.of("invoice"), mode))
                .isInstanceOf(ChronelConfigurationException.class)
                .hasMessageContaining("requires " + requiredDatabase);
    }

    @DisplayName("Rejects SQL and array metacharacters in task names")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"a,b", "a'", "b}", "c\"", "x\\y"})
    void nativeRegistryRejectsSqlAndArrayMetacharacters(final String name) {
        assertThatThrownBy(() -> new PostgresTaskGateway(new JdbcTemplate(), Set.of(name), false)).isInstanceOf(
                InvalidTaskKeyException.class);
    }
}
