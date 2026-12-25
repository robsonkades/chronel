package io.github.robsonkades.chronel.scheduler.internal.persistence.query;

import java.util.Set;
import java.util.stream.Collectors;

import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskKeyException;
import io.github.robsonkades.chronel.scheduler.internal.TaskIdentifiers;

/**
 * PostgreSQL statements using a stable task-name selection and values tables for paged writes.
 */
public final class PostgresQueries {
    /**
     * Wall-clock time that can advance within a transaction.
     */
    public static final String CLOCK = "select clock_timestamp()";

    /**
     * Locks only queue rows while skipping competing workers' locks.
     */
    private static final String LOCK_DUE = """
            select t.task_name, t.task_id, t.payload, t.execution_time, t.consecutive_failures from chronel_task t %s
            where not t.picked and not t.paused and t.execution_time <= ? %s
            order by t.execution_time, t.priority desc, t.task_name, t.task_id
            limit ? for update of t skip locked
            """;
    /**
     * Grants selected keys using a common worker and one token per input row.
     */
    private static final String MARK_CLAIMS = """
            update chronel_task t set picked=true, picked_by=?, claim_token=c.token, last_heartbeat=?, version=t.version+1
            from (values %s) as c(name,id,token)
            where t.task_name=c.name and t.task_id=c.id and not t.picked and not t.paused
            """;
    /**
     * Lists stale heartbeats in key order for a second check under lock.
     */
    private static final String EXPIRED = """
            select t.task_name, t.task_id from chronel_task t %s
            where t.picked and t.last_heartbeat <= ? %s
            order by t.task_name, t.task_id limit ?
            """;
    /**
     * Restricts a queue alias to one published registry ID.
     */
    private static final String JOIN = "join chronel_registry r on r.registry_id=? and r.task_name=t.task_name";

    /**
     * Locks matching tokens in composite key order and returns the input slot.
     */
    private static final String LOCK_COMPLETIONS = """
            select c.slot, t.scheduled_time, t.last_heartbeat, t.recurrence
            from (values %s) as c(slot,name,id,token)
            join chronel_task t on t.task_name=c.name and t.task_id=c.id and t.claim_token=c.token
            where t.picked
            order by t.task_name, t.task_id for update of t
            """;
    /**
     * Advances each matching recurrence to its own due time.
     */
    private static final String REARM = """
            update chronel_task t set picked=false, picked_by=null, claim_token=null, last_heartbeat=null, last_success=?, scheduled_time=c.due, execution_time=c.due, consecutive_failures=0, version=t.version+1
            from (values %s) as c(name,id,token,due)
            where t.task_name=c.name and t.task_id=c.id and t.claim_token=c.token
            """;
    /**
     * Removes one-time rows by matching both key components and token.
     */
    private static final String DELETE = """
            delete from chronel_task t using (values %s) as c(name,id,token)
            where t.task_name=c.name and t.task_id=c.id and t.claim_token=c.token
            """;

    /**
     * Values tuple containing task name, instance ID and attempt token.
     */
    private static final String KEY_AND_TOKEN = "(?,?,?)";

    /**
     * Groups PostgreSQL SQL construction for use by independent selections.
     */
    private PostgresQueries() {
    }

    /**
     * Chooses a registry join or embeds a constant array of validated identifiers.
     *
     * @param names task names visible to this selection
     * @param join  whether to filter by registry ID
     * @return both statements for this worker selection
     */
    public static Selection selection(final Set<String> names, final boolean join) {
        final var membership = join ? JOIN : "";
        final var filter = join ? "" : "and t.task_name = any (" + postgresNames(names) + ")";
        return new Selection(LOCK_DUE.formatted(membership, filter), EXPIRED.formatted(membership, filter));
    }

    /**
     * Builds a grant with one token per input key.
     *
     * @param count number of rows represented in the statement
     * @return a parameterized update joined to the input page
     * @throws IllegalArgumentException for an empty or negative page size
     */
    public static String markClaims(final int count) {
        return MARK_CLAIMS.formatted(StandardSql.repeat(KEY_AND_TOKEN, count));
    }

    /**
     * Assigns zero-based slots before ordering rows for completion locks.
     *
     * @param count number of rows represented in the statement
     * @return a locking query that maps each result to its input claim
     * @throws IllegalArgumentException if the count is below one
     */
    public static String lockCompletions(final int count) {
        // Slots map ordered results back to the input even when stale tokens are excluded.
        if (count < 1) {
            throw new IllegalArgumentException("Expected at least one claim");
        }
        final var values = new StringBuilder("(0,?,?,?)");
        for (int slot = 1; slot < count; slot++) {
            values.append(",(").append(slot).append(",?,?,?)");
        }
        return LOCK_COMPLETIONS.formatted(values);
    }

    /**
     * Binds a due time alongside every key and ownership token.
     *
     * @param count number of rows represented in the statement
     * @return the recurrence update for this page
     * @throws IllegalArgumentException if the count is below one
     */
    public static String rearm(final int count) {
        return REARM.formatted(StandardSql.repeat("(?,?,?,?)", count));
    }

    /**
     * Matches one-time instances against a page of completed claims.
     *
     * @param count number of rows represented in the statement
     * @return the deletion statement for this page
     * @throws IllegalArgumentException if the count is below one
     */
    public static String delete(final int count) {
        return DELETE.formatted(StandardSql.repeat(KEY_AND_TOKEN, count));
    }

    /**
     * Validates each identifier and quotes any spelling of NULL to preserve its literal meaning.
     *
     * @param names task names visible to this selection
     * @return a PostgreSQL varchar array literal
     * @throws InvalidTaskKeyException if a name violates the key rules
     */
    private static String postgresNames(final Set<String> names) {
        // The registry is immutable. Let a prepared plan reuse a constant array instead of
        // transmitting thousands of parameters for each poll. The key alphabet excludes
        // SQL and array metacharacters. PostgreSQL treats unquoted NULL specially.
        return names.stream().map(name -> {
            TaskIdentifiers.validateName(name);
            return "NULL".equalsIgnoreCase(name) ? "\"" + name + "\"" : name;
        }).collect(Collectors.joining(",", "'{", "}'::varchar[]"));
    }

    /**
     * Pairs acquisition and recovery queries built from the same immutable filter.
     *
     * @param lockDue locking read for due tasks
     * @param expired lookup of candidate expired leases
     */
    public record Selection(String lockDue, String expired) {
    }
}
