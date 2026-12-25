package io.github.robsonkades.chronel.scheduler.internal.persistence.query;

/**
 * Statements that compare task identifiers. Each dialect builds one immutable set.
 * Versioned writes always bind the new values first, then the name, ID and version.
 */
public final class TaskKeySql {

    /**
     * Projection consumed in order when reconstructing a locked row.
     */
    private static final String STATE = "select scheduled_time,paused,consecutive_failures,last_heartbeat,version,recurrence from chronel_task";
    /**
     * Clears all ownership fields and increments the row version.
     */
    private static final String RELEASE_FIELDS = "picked=?, picked_by=null, claim_token=null, last_heartbeat=null, version=version+1";
    /**
     * Shared assignments for advancing a successful or exhausted recurrence.
     */
    private static final String ADVANCE = "=?, scheduled_time=?, execution_time=?, consecutive_failures=0, " + RELEASE_FIELDS;
    /**
     * Tests presence under the composite key.
     */
    public final String exists;
    /**
     * Locks the current row by key, including paused instances.
     */
    public final String lock;
    /**
     * Locks only a row that still carries the expected attempt token.
     */
    public final String lockClaim;
    /**
     * Updates the pause flag and failure budget while preserving any active lease.
     */
    public final String setPaused;
    /**
     * Advances the last heartbeat and row version together.
     */
    public final String heartbeat;
    /**
     * Returns an unstarted attempt without changing its timing or failure history.
     */
    public final String release;
    /**
     * Deletes a row by key and the version observed under lock.
     */
    public final String delete;
    /**
     * Sets the retry time while preserving the nominal occurrence time.
     */
    public final String retry;
    /**
     * Records the last failure and pauses work for explicit intervention.
     */
    public final String exhausted;
    /**
     * Records success and schedules the next occurrence with a fresh attempt budget.
     */
    public final String succeed;
    /**
     * Records exhaustion and advances a recurrence without reporting success.
     */
    public final String skipFailed;
    /**
     * Placeholder including any dialect-specific identifier cast.
     */
    private final String parameter;

    /**
     * Builds SQL with a consistent name, ID and version parameter order for writes.
     *
     * @param parameter  placeholder for each ASCII key component
     * @param tableHint  locking clause after the table name, possibly empty
     * @param lockSuffix trailing locking clause, possibly empty
     */
    TaskKeySql(final String parameter, final String tableHint, final String lockSuffix) {
        this.parameter = parameter;
        final var key = " where task_name=" + parameter + " and task_id=" + parameter;
        final var locked = key + " and version=?";
        exists = "select 1 from chronel_task" + key;
        lock = STATE + tableHint + key + lockSuffix;
        lockClaim = STATE + tableHint + key + " and claim_token=?" + lockSuffix;
        setPaused = "update chronel_task set paused=?, consecutive_failures=?, version=version+1" + locked;
        heartbeat = "update chronel_task set last_heartbeat=?, version=version+1" + locked;
        release = "update chronel_task set " + RELEASE_FIELDS + locked;
        delete = "delete from chronel_task" + locked;
        retry = "update chronel_task set last_failure=?, execution_time=?, consecutive_failures=?, " + RELEASE_FIELDS + locked;
        exhausted = "update chronel_task set last_failure=?, paused=?, consecutive_failures=?, " + RELEASE_FIELDS + locked;
        succeed = "update chronel_task set last_success" + ADVANCE + locked;
        skipFailed = "update chronel_task set last_failure" + ADVANCE + locked;
    }

    /**
     * Expands the dialect's identifier placeholder for a name filter.
     *
     * @param count positive number of names
     * @return a comma-separated parameter list
     */
    String parameters(final int count) {
        return StandardSql.repeat(parameter, count);
    }

    /**
     * Finds previously materialized static recurrences.
     *
     * @param count number of task names to test
     * @return a query restricted to the reserved instance ID
     */
    public String registered(final int count) {
        return "select task_name from chronel_task where task_id='recurring' and task_name in (" + parameters(count) + ")";
    }

    /**
     * Selects recovery candidates using an explicit name list.
     *
     * @param count number of bound names
     * @return the ordered candidate query
     */
    public String expired(final int count) {
        return expiredFilter(parameters(count));
    }

    /**
     * Selects recovery candidates for one published registry.
     *
     * @return the query accepting a registry ID after the cutoff
     */
    public String expiredRegistry() {
        return expiredFilter(StandardSql.REGISTRY);
    }

    /**
     * Applies the same heartbeat boundary to both selection modes.
     *
     * @param names trusted parameter list or registry subquery
     * @return the candidate query in key order
     */
    private String expiredFilter(final String names) {
        return """
                select task_name, task_id from chronel_task
                where picked=? and last_heartbeat <= ? and task_name in (%s)
                order by task_name, task_id
                """.formatted(names);
    }
}
