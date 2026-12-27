package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Queue installation scripts")
class QueueSchemaTest {
    private static final Pattern TABLE = Pattern.compile("create\\s+table\\s+(?:if not exists\\s+)?(\\w+)");
    private static final Pattern COLUMN = Pattern.compile("(?:^|,)(\\w+) ");

    @DisplayName("Preserves queue columns, the ownership constraint, and the registry key")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"h2", "mysql", "postgresql", "sqlserver", "mysql-striped", "sqlserver-striped",
            "mysql-static-striped", "sqlserver-static-striped"})
    void installerKeepsOneQueueAndTheSameLogicalKeys(final String layout) throws IOException {
        final var sql = schema(layout);
        assertThat(TABLE.matcher(sql).results().map(match -> match.group(1))).containsExactly(
                "chronel_task",
                "chronel_registry"
        );
        assertThat(sql).contains(
                "constraint chronel_ownership",
                "registry_id varchar(64)",
                "task_name varchar(128)",
                "primary key(registry_id,task_name)"
        );
        if (layout.contains("-static-")) {
            assertThat(sql).contains("create table chronel_task(", "task_id='recurring'", "& 31")
                    .doesNotContain("alter table", "drop table", "create table if not exists chronel_task");
        } else {
            assertThat(sql).containsPattern("alter table chronel_task add (column if not exists )?recurrence ");
        }

        final var start = "chronel_task(";
        final var end = layout.endsWith("-striped") ? ",lane " : ",primary key";
        assertThat(sql).containsSubsequence(start, end);
        final var columns = sql.substring(sql.indexOf(start) + start.length(), sql.indexOf(end));
        assertThat(COLUMN.matcher(columns).results().map(match -> match.group(1))).containsExactlyInAnyOrder(
                "task_name",
                "task_id",
                "payload",
                "recurrence",
                "scheduled_time",
                "execution_time",
                "priority",
                "paused",
                "picked",
                "picked_by",
                "claim_token",
                "last_heartbeat",
                "last_success",
                "last_failure",
                "consecutive_failures",
                "version"
        );
    }

    @DisplayName("Indexes due tasks and expired claims in the standard queue")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"h2", "mysql", "postgresql", "sqlserver"})
    void standardQueueIndexesDueAndExpiredTasks(final String layout) throws IOException {
        assertThat(schema(layout))
                .contains("primary key(task_name,task_id)", "chronel_due", "chronel_expired")
                .doesNotContain("chronel_lane", "chronel_turn");
    }

    @DisplayName("Keeps logical task keys unique across MySQL lanes")
    @Test
    void mysqlLanesKeepTheLogicalKeyUnique() throws IOException {
        assertThat(schema("mysql-striped"))
                .contains(
                        "constraint chronel_lane",
                        "primary key(lane,task_name,task_id)",
                        "& 31",
                        "unique key chronel_key(task_name,task_id)",
                        "row_format=redundant"
                )
                .doesNotContain("chronel_due", "chronel_expired");
    }

    @DisplayName("Keeps logical task keys unique across SQL Server lanes")
    @Test
    void sqlServerLanesKeepTheLogicalKeyUnique() throws IOException {
        assertThat(schema("sqlserver-striped"))
                .contains(
                        "index chronel_lane",
                        "(lane,task_name,task_id)",
                        "& 31",
                        "primary key nonclustered(task_name,task_id)",
                        "create sequence chronel_turn"
                )
                .doesNotContain("chronel_due", "chronel_expired");
    }

    private static String schema(final String layout) throws IOException {
        final var resource = new ClassPathResource("io/github/robsonkades/chronel/scheduler/schema-" + layout + ".sql");
        return resource
                .getContentAsString(StandardCharsets.UTF_8)
                .toLowerCase(Locale.ROOT)
                .replaceAll("(?m)--.*$", "")
                .replaceAll("\\s+", " ")
                .replaceAll(" *\\( *", "(")
                .replaceAll(" *\\)", ")")
                .replaceAll(" *, *", ",")
                .replaceAll(" *= *", "=");
    }
}
