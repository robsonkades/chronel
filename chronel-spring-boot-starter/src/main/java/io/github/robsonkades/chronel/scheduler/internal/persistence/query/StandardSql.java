package io.github.robsonkades.chronel.scheduler.internal.persistence.query;

/**
 * SQL shared across dialects.
 */
public final class StandardSql {
    /**
     * Database clock used by the generic JDBC fallback.
     */
    public static final String CLOCK = "select current_timestamp";
    /**
     * Counts pending rows, the overdue subset and paused rows in one scan.
     */
    public static final String QUEUE_COUNTS = """
            select sum(case when paused=? and picked=? then 1.0 else 0 end),
                   sum(case when paused=? and picked=? and execution_time <= ? then 1.0 else 0 end),
                   sum(case when paused=? then 1.0 else 0 end)
            from chronel_task
            """;
    /**
     * Initializes an unclaimed row with zero failures and version zero.
     */
    public static final String INSERT = """
            insert into chronel_task (task_name,task_id,payload,scheduled_time,execution_time,priority,
                paused,picked,recurrence,consecutive_failures,version)
            values (?,?,?,?,?,?,?,?,?,0,0)
            """;
    /**
     * Common key statements using a trailing {@code FOR UPDATE} lock.
     */
    public static final TaskKeySql TASKS = new TaskKeySql("?", "", " for update");
    /**
     * Marks a locked row only while it remains unpaused and available.
     */
    public static final String MARK_CLAIM = """
            update chronel_task set picked=true, picked_by=?, claim_token=?, last_heartbeat=?, version=version+1
            where task_name=? and task_id=? and picked=false and paused=false
            """;
    /**
     * Name filter binding a single published registry ID.
     */
    static final String REGISTRY = "select task_name from chronel_registry where registry_id=?";

    /**
     * Groups shared statements independently of any JDBC connection.
     */
    private StandardSql() {
    }

    /**
     * Builds a locking read ordered by due time, priority and composite key.
     *
     * @param count    number of names when binding directly
     * @param registry whether to bind a registry ID instead
     * @return the selection statement, with the row limit set by JDBC
     */
    public static String lockDue(final int count, final boolean registry) {
        return """
                select task_name, task_id, payload, execution_time, consecutive_failures from chronel_task
                where picked=false and paused=false and execution_time <= ? and task_name in (%s)
                order by execution_time, priority desc, task_name, task_id
                for update
                """.formatted(registry ? StandardSql.REGISTRY : StandardSql.repeat("?", count));
    }

    /**
     * Expands a trusted SQL fragment into a comma-separated list.
     *
     * @param element fragment containing placeholders
     * @param count   number of copies
     * @return a nonempty list with no trailing separator
     * @throws IllegalArgumentException if the count is not positive
     */
    static String repeat(final String element, final int count) {
        if (count < 1) {
            throw new IllegalArgumentException("Expected at least one SQL list element");
        }
        return element + ("," + element).repeat(count - 1);
    }
}
