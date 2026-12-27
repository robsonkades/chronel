package io.github.robsonkades.chronel.scheduler.internal.persistence.query;

/**
 * MySQL statements for the standard InnoDB queue and the striped queue. Striped writes expand a JSON page into
 * typed keys and reuse the physical lane selected under lock.
 */
public final class MySqlQueries {
    /**
     * UTC server time with microsecond precision.
     */
    public static final String CLOCK = "select utc_timestamp(6)";
    /**
     * Grants one previously locked row using binary owner and attempt IDs.
     */
    public static final String MARK_CLAIM = """
            update chronel_task set picked=1, picked_by=?, claim_token=?, last_heartbeat=?, version=version+1
            where task_name=? and task_id=? and picked=0 and paused=0
            """;
    /**
     * Low ten bits of a server counter used solely to vary the starting lane.
     */
    public static final String TURN = "select uuid_short() & 1023";
    /**
     * Nonlocking eligibility probe for an idle registry.
     */
    public static final String HAS_DUE = """
            select exists (
                select 1 from chronel_task t
                where t.picked=0 and t.paused=0 and t.execution_time<=utc_timestamp(6)
                  and t.task_name in (select task_name from chronel_registry where registry_id=?)
            )
            """;
    // Stop at the first eligible row, without locking an entire lane during idle polls.
    /**
     * Locks the highest-ranked eligible rows within one lane.
     */
    public static final String STRIPED_DUE = """
            select t.task_name,t.task_id,t.payload,t.execution_time,t.consecutive_failures
            from chronel_task t force index (primary)
            where t.lane=? and t.picked=0 and t.paused=0 and t.execution_time<=utc_timestamp(6)
              and t.task_name in (select task_name from chronel_registry where registry_id=?)
            order by t.execution_time,t.priority desc,t.task_name,t.task_id
            limit ? for update of t skip locked
            """;
    /**
     * Ordered standard selection that skips rows locked by other transactions.
     */
    private static final String LOCK_DUE = """
            select task_name, task_id, payload, execution_time, consecutive_failures from chronel_task
            where picked=0 and paused=0 and execution_time <= ? and task_name in (%s)
            order by execution_time, priority desc, task_name, task_id
            limit ? for update skip locked
            """;

    // Only ASCII identifiers, UUIDs and UTC times enter this typed parameter.
    /**
     * Typed JSON projection joined by lane and both case-sensitive key components.
     */
    private static final String PAGE = """
            json_table(?, '$[*]' columns (
                slot for ordinality,
                task_name varchar(128) character set ascii collate ascii_bin path '$[0]' error on error,
                task_id varchar(128) character set ascii collate ascii_bin path '$[1]' error on error,
                token char(36) character set ascii path '$[2]' error on error,
                lane int path '$[3]' error on error%s
            )) c straight_join chronel_task t force index (primary)
              on t.lane=c.lane and t.task_name=c.task_name and t.task_id=c.task_id
            """;
    /**
     * Page projection for operations without a new due time.
     */
    private static final String KEYS = PAGE.formatted("");
    /**
     * Grants a locked page and starts its leases at the time of the update.
     */
    public static final String GRANT = "update " + KEYS + """
            set t.picked=1,t.picked_by=?,t.claim_token=uuid_to_bin(c.token),
                t.last_heartbeat=utc_timestamp(6),t.version=t.version+1
            where t.picked=0 and t.paused=0
            """;
    /**
     * Token equality predicate guarding completion writes.
     */
    private static final String OWNED = " and t.claim_token=uuid_to_bin(c.token) ";
    /**
     * Locks matching tokens and returns one-based JSON positions for mapping results.
     */
    public static final String LOCK = "select c.slot,t.scheduled_time,t.last_heartbeat,t.recurrence from " + KEYS + OWNED + "where t.picked=1 order by c.slot for update of t";
    /**
     * Advances successful recurrences with per-row UTC due times.
     */
    public static final String REARM = "update " + PAGE.formatted(", due datetime(6) path '$[4]' error on error") + OWNED + """
            set t.last_success=?,t.scheduled_time=c.due,t.execution_time=c.due,t.consecutive_failures=0,
                t.picked=0,t.picked_by=null,t.claim_token=null,t.last_heartbeat=null,t.version=t.version+1
            """;
    /**
     * Deletes completed one-time rows whose tokens still match.
     */
    public static final String DELETE = "delete t from " + KEYS + OWNED;

    /**
     * Keeps statement construction independent of a database connection.
     */
    private MySqlQueries() {
    }

    /**
     * Builds the standard InnoDB acquisition query.
     *
     * @param count    number of directly bound names
     * @param registry whether to use a registry subquery
     * @return the locking statement with a bound row limit
     */
    public static String lockDue(final int count, final boolean registry) {
        return LOCK_DUE.formatted(registry ? StandardSql.REGISTRY : StandardSql.repeat("?", count));
    }
}
