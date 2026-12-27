package io.github.robsonkades.chronel.scheduler.internal.persistence.query;

import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

@DisplayName("Database-specific SQL queries")
class DialectQueriesTest {
    @DisplayName("Binds the registry ID before the cutoff and limit in both queries")
    @Test
    void indexedRegistryBindsTheSameIdBeforeCutoffAndLimitForBothLookups() {
        final var selection = PostgresQueries.selection(Set.of("invoice"), true);
        for (final var sql : new String[]{selection.lockDue(), selection.expired()}) {
            assertThat(sql)
                    .containsSubsequence("r.registry_id=?", "<= ?", "limit ?")
                    .doesNotContain("invoice", "any (");
            assertThat(parameters(sql)).isEqualTo(3);
        }
    }

    @DisplayName("Preserves the literal task name nUll during acquisition and recovery")
    @Test
    void constantRegistryKeepsNullAsATaskNameInBothLookups() {
        final var selection = PostgresQueries.selection(Set.of("nUll"), false);
        for (final var sql : new String[]{selection.lockDue(), selection.expired()}) {
            assertThat(sql).contains("'{\"nUll\"}'::varchar[]").doesNotContain("chronel_registry");
            assertThat(parameters(sql)).isEqualTo(2);
        }
    }

    @DisplayName("Allocates parameters for each PostgreSQL batch entry's key, token, and timestamps")
    @ParameterizedTest(name = "batch size = {0}")
    @ValueSource(ints = {1, 2, 2048, 8192})
    void batchParametersMatchKeysTokensAndTimestamps(final int size) {
        assertThat(parameters(PostgresQueries.markClaims(size))).isEqualTo(2 + 3 * size);
        assertThat(parameters(PostgresQueries.lockCompletions(size))).isEqualTo(3 * size);
        assertThat(parameters(PostgresQueries.rearm(size))).isEqualTo(1 + 4 * size);
        assertThat(parameters(PostgresQueries.delete(size))).isEqualTo(3 * size);
    }

    @DisplayName("Preserves each task's position when locking PostgreSQL completions")
    @Test
    void preservesThePositionOfEachCompletion() {
        assertThat(PostgresQueries.lockCompletions(2)).contains("(0,?,?,?),(1,?,?,?)");
    }

    @DisplayName("Rejects empty batches on PostgreSQL and SQL Server")
    @Test
    void rejectsEmptyBatches() {
        assertThatIllegalArgumentException().isThrownBy(() -> PostgresQueries.lockCompletions(0));
        assertThatIllegalArgumentException().isThrownBy(() -> PostgresQueries.markClaims(0));
        assertThatIllegalArgumentException().isThrownBy(() -> SqlServerQueries.lockCompletions(0));
    }

    @DisplayName("Binds task names and limits in the order required by MySQL and SQL Server")
    @Test
    void limitAndNamesFollowTheDriverBindingOrder() {
        assertThat(MySqlQueries.lockDue(2, false)).containsSubsequence(
                "execution_time <= ?",
                "task_name in (?,?)",
                "limit ?"
        );
        assertThat(SqlServerQueries.lockDue(2)).containsSubsequence(
                "top (?)",
                "execution_time <= ?",
                "task_name in (cast(? as varchar(128)),cast(? as varchar(128)))"
        );
    }

    @DisplayName("Casts only key parameters and retains the SQL Server version check")
    @Test
    void sqlServerTypesOnlyKeyParametersAndPreservesTheVersionGuard() {
        final var sql = SqlServerQueries.TASKS;
        final var key = "where task_name=cast(? as varchar(128)) and task_id=cast(? as varchar(128))";
        assertThat(sql.exists).endsWith(key);
        assertThat(sql.lock).endsWith("with (updlock) " + key);
        assertThat(sql.lockClaim).endsWith(key + " and claim_token=?");
        for (final var write : new String[]{sql.setPaused, sql.heartbeat, sql.release, sql.delete, sql.retry, sql.exhausted, sql.succeed, sql.skipFailed}) {
            assertThat(write).endsWith(key + " and version=?").doesNotContain("cast(task_");
        }
        assertThat(parameters(sql.succeed)).isEqualTo(7);
        assertThat(parameters(sql.delete)).isEqualTo(3);
        assertThat(parameters(sql.expired(3))).isEqualTo(5);
        assertThat(sql.expired(1)).contains("task_name in (cast(? as varchar(128)))");
        assertThat(sql.registered(1)).endsWith("task_name in (cast(? as varchar(128)))");
    }

    @DisplayName("Sets the lease time after locking and checks the SQL Server OUTPUT row count")
    @Test
    void outputAcquisitionTakesTheLeaseTimeAfterLockingAndChecksTheWriteCount() {
        final var grant = SqlServerQueries.grant(2, true);
        assertThat(parameters(grant)).isEqualTo(5);
        assertThat(grant).containsSubsequence(
                "@limit int=?",
                "@worker uniqueidentifier=?",
                "insert @due",
                "updlock,readpast,readcommittedlock,index(chronel_due)",
                "picked=0 and paused=0",
                "execution_time <= @cutoff",
                "task_name in (cast(? as varchar(128)),cast(? as varchar(128)))",
                "order by execution_time,priority desc,task_name,task_id",
                "@heartbeat datetimeoffset(6)=sysutcdatetime()",
                "substring(?,(d.slot-1)*36+1,36)",
                "output d.slot",
                "t.version=d.version",
                "@@rowcount<>@expected"
        );
        assertThat(SqlServerQueries.expired(1)).contains("picked=1", "task_name in (cast(? as varchar(128)))");
        assertThatIllegalArgumentException().isThrownBy(() -> SqlServerQueries.grant(0, true));
    }

    @DisplayName("Limits the preliminary lookup and still performs the locking read")
    @Test
    void snapshotProbeOnlyBoundsOneNameAndDoesNotReplaceTheLockingRead() {
        final var read = SqlServerQueries.grant(1, true);
        assertThat(parameters(read)).isEqualTo(4);
        assertThat(read).containsSubsequence(
                "@name varchar(128)=?",
                "select top (1) @floor=execution_time",
                "readcommitted,index(chronel_due)",
                "task_name=@name",
                "if @floor is null return",
                "insert @due",
                "updlock,readpast,readcommittedlock",
                "picked=0 and paused=0",
                "execution_time <= @cutoff and execution_time >= @floor and task_name=@name",
                "@heartbeat datetimeoffset(6)=sysutcdatetime()",
                "t.version=d.version"
        );
        assertThat(SqlServerQueries.grant(1, false)).doesNotContain("@floor");
        assertThat(SqlServerQueries.grant(2, true))
                .isEqualTo(SqlServerQueries.grant(2, false))
                .doesNotContain("@floor");
    }

    @DisplayName("Binds typed keys and tokens for each SQL Server batch entry")
    @ParameterizedTest(name = "batch size = {0}")
    @ValueSource(ints = {1, 8, 128, 256})
    void sqlServerCompletionBindsTypedKeysAndTokensForEverySlot(final int size) {
        final var lock = SqlServerQueries.lockCompletions(size);
        final var rearm = SqlServerQueries.rearm(size);
        final var delete = SqlServerQueries.delete(size);
        assertThat(parameters(lock)).isEqualTo(3 * size);
        assertThat(parameters(rearm)).isEqualTo(1 + 4 * size);
        assertThat(parameters(delete)).isEqualTo(3 * size);
        assertThat(lock).contains("updlock", "order by c.slot", "t.picked=1");
        for (final var sql : new String[]{lock, rearm, delete}) {
            assertThat(sql).contains(
                    "cast(? as varchar(128)),cast(? as varchar(128)),cast(? as uniqueidentifier)",
                    "t.claim_token=c.token"
            );
        }
        assertThat(rearm).contains("version=t.version+1").doesNotContain("t.picked=1");
        assertThat(delete).doesNotContain("t.picked=1");
    }

    @DisplayName("Uses plain parameters and FOR UPDATE locks on other databases")
    @Test
    void otherDatabasesKeepPlainParametersAndForUpdateLocks() {
        final var sql = StandardSql.TASKS;
        final var key = "where task_name=? and task_id=?";
        assertThat(sql.lock).endsWith(key + " for update");
        assertThat(sql.lockClaim).endsWith(key + " and claim_token=? for update");
        assertThat(sql.succeed).endsWith(key + " and version=?");
        assertThat(sql.expired(2)).contains("task_name in (?,?)");
        assertThat(sql.registered(2)).endsWith("task_name in (?,?)");
    }

    private static long parameters(final String sql) {
        return sql.chars().filter(c -> c == '?').count();
    }
}
