package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.robsonkades.chronel.scheduler.ChronelProperties.Acquisition;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;
import io.github.robsonkades.chronel.scheduler.exception.TaskRegistryException;
import io.github.robsonkades.chronel.scheduler.exception.TaskTransactionException;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.MySqlQueries;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.SqlServerQueries;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Task acquisition by registry and lane")
class RegistryGatewayTest {
    @DisplayName("Rejects auto-commit on a separate data source during a programmatic transaction")
    @Test
    void programmaticTransactionRejectsAutoCommitOnAnotherDataSource() {
        final var business = new DriverManagerDataSource("jdbc:h2:mem:business");
        final var queue = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:queue"));
        final var tx = new TransactionTemplate(new DataSourceTransactionManager(business));
        tx.executeWithoutResult(status -> {
            queue.queryForObject("select 1", Integer.class);
            assertThatThrownBy(() -> TaskJdbc.requireTransaction(queue))
                    .isInstanceOf(TaskTransactionException.class)
                    .hasMessageContaining("auto-commit");
        });
    }

    @DisplayName("Restricts acquisition and recovery to registered tasks")
    @Test
    void publicationAndSubsetsFilterAcquisitionAndRecovery() {
        final var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        final var schema = new ClassPathResource("io/github/robsonkades/chronel/scheduler/schema-h2.sql");
        new ResourceDatabasePopulator(schema).execute(ds);
        final var jdbc = new JdbcTemplate(ds);
        assertThat(jdbc.queryForObject(
                "select count(*) from information_schema.tables " + "where table_name = 'CHRONEL_REGISTRY'",
                Integer.class
        )).isZero();
        final var registry = new ByteArrayResource("SET @chronel_acquisition = 'registry';".getBytes(StandardCharsets.UTF_8));
        new ResourceDatabasePopulator(registry, schema).execute(ds);
        final var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        final var all = TaskGatewayFactory.create(jdbc, Set.of("x", "X"), Acquisition.REGISTRY);
        final var only = all.forNames(Set.of("x"));
        final var key = new TaskKey("x", "id");
        final var upper = new TaskKey("X", "id");
        assertThatThrownBy(all::prepareWorker).isInstanceOf(TaskTransactionException.class);
        tx.executeWithoutResult(status -> {
            all.prepareWorker();
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("select count(*) from chronel_registry", Integer.class)).isZero();
        tx.executeWithoutResult(status -> {
            all.prepareWorker();
            only.prepareWorker();
            all.prepareWorker();
            assertThat(jdbc.queryForObject("select count(*) from chronel_registry", Integer.class)).isEqualTo(3);
            all.insert(upper, "null", Instant.EPOCH, 2);
            all.insert(key, "null", Instant.EPOCH, 1);
            final var worker = UUID.randomUUID();
            assertThat(only.acquire(worker, 2)).singleElement().satisfies(c -> assertThat(c.key()).isEqualTo(key));
            assertThat(all.acquire(worker, 2)).singleElement().satisfies(c -> assertThat(c.key()).isEqualTo(upper));
            final var cutoff = all.now().plusSeconds(1);
            assertThat(only.expired(cutoff, 2)).containsExactly(key);
            assertThat(all.expired(cutoff, 2)).containsExactly(upper, key);
            jdbc.update(
                    "delete from chronel_registry where registry_id=? and task_name=?",
                    Membership.of(Set.of("X", "x")).id(),
                    "X"
            );
            assertThatThrownBy(all::prepareWorker).isInstanceOf(TaskRegistryException.class);
        });
        assertThatThrownBy(() -> TaskGatewayFactory.create(jdbc, Set.of("x"), Acquisition.MYSQL_STRIPED)).isInstanceOf(
                ChronelConfigurationException.class);
        assertThatThrownBy(() -> TaskGatewayFactory.create(
                jdbc,
                Set.of("x"),
                Acquisition.SQLSERVER_STRIPED
        )).isInstanceOf(ChronelConfigurationException.class);
    }

    @DisplayName("Requires striped mode for MySQL batches and verifies claim ownership")
    @Test
    void mysqlBatchRequiresStripedModeAndPreservesOwnershipChecks() {
        final var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:mysqlSelection", "sa", ""));
        final var names = Set.of("x", "y");
        assertThat(new MySqlTaskGateway(jdbc, names, true, false).batch()).isEmpty();
        final var gateway = new MySqlTaskGateway(jdbc, names, true, true);
        assertThat(gateway.forNames(Set.of("x")).batch()).isPresent();
        assertThat(MySqlQueries.HAS_DUE).contains("exists", "registry_id=?");
        assertThat(MySqlQueries.TURN).contains("uuid_short() & 1023");
        for (int offset = 0; offset < 2; offset++) {
            final var phase = offset;
            final var visited = java.util.stream.IntStream
                    .range(0, 32)
                    .map(i -> MySqlTaskGateway.firstLane(i * 2 + phase))
                    .distinct()
                    .count();
            assertThat(visited).isEqualTo(32);
        }
        assertThat(MySqlQueries.STRIPED_DUE).containsSubsequence(
                "t.lane=?",
                "t.picked=0",
                "t.paused=0",
                "chronel_registry",
                "order by t.execution_time,t.priority desc,t.task_name,t.task_id",
                "limit ? for update of t skip locked"
        );
        assertThat(MySqlQueries.GRANT).contains("t.last_heartbeat=utc_timestamp(6)", "t.version=t.version+1");
        for (final var sql : new String[]{MySqlQueries.LOCK, MySqlQueries.REARM, MySqlQueries.DELETE}) {
            assertThat(sql).contains(
                    "json_table(?",
                    "lane int path '$[3]'",
                    "t.lane=c.lane",
                    "t.task_name=c.task_name",
                    "t.task_id=c.task_id",
                    "t.claim_token=uuid_to_bin(c.token)"
            );
        }
    }

    @DisplayName("Verifies ownership and lease expiry on every lane")
    @Test
    void stripedGrantsKeepOwnershipAndLeaseChecksOnEveryLane() {
        assertThat(SqlServerQueries.registryGrant(true)).containsSubsequence(
                "@registry varchar(64)=?",
                "next value for chronel_turn",
                "updlock,readpast,readcommittedlock",
                "lane=@lane",
                "chronel_registry",
                "order by execution_time,priority desc,task_name,task_id",
                "@heartbeat datetimeoffset",
                "inserted.consecutive_failures,@lane",
                "t.version=d.version",
                "t.lane=@lane",
                "@@rowcount<>@expected"
        );
        assertThat(SqlServerQueries.registryGrant(false)).contains("chronel_registry").doesNotContain("@lane");
        for (final var sql : new String[]{SqlServerQueries.STRIPED_LOCK, SqlServerQueries.STRIPED_REARM, SqlServerQueries.STRIPED_DELETE}) {
            assertThat(sql).contains(
                    "openjson(?)",
                    "t.task_name=c.name",
                    "t.task_id=c.id",
                    "t.claim_token=c.token",
                    "t.lane=c.lane"
            );
        }
    }
}
