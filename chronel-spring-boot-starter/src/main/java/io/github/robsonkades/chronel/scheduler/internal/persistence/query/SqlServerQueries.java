package io.github.robsonkades.chronel.scheduler.internal.persistence.query;

/**
 * SQL Server statements for lock-based acquisition, single-request grants and grouped completion. Explicit
 * parameter casts keep identifier comparisons aligned with the indexed ASCII columns.
 */
public final class SqlServerQueries {
    /**
     * UTC server time used when timestamps are read independently of a grant.
     */
    public static final String CLOCK = "select sysutcdatetime()";

    // The driver sends Java strings as NVARCHAR by default. Cast the ASCII key
    // parameters so SQL Server can seek the VARCHAR columns without converting them.
    /**
     * Key predicates with VARCHAR parameters and update locks on reads.
     */
    public static final TaskKeySql TASKS = new TaskKeySql("cast(? as varchar(128))", " with (updlock)", "");
    /**
     * Grants one row on the default JDBC batch path.
     */
    public static final String MARK_CLAIM = """
            declare @name varchar(128) = ?, @id varchar(128) = ?;
            update chronel_task set picked=1, picked_by=?, claim_token=?, last_heartbeat=?, version=version+1
            where task_name=@name and task_id=@id and picked=0 and paused=0
            """;

    // With RCSI the initial index read does not queue behind another poller's update locks.
    // Its only result is a lower bound for this request. Never reuse it across polls: a resume,
    // retry or late submission can make an older time eligible again.
    /**
     * Default ordered selection with a bound TOP limit and read-past locking.
     */
    private static final String LOCK_DUE = """
            select top (?) task_name, task_id, payload, execution_time, consecutive_failures
            from chronel_task with (updlock, readpast, readcommittedlock)
            where picked=0 and paused=0 and execution_time <= ? and task_name in (%s)
            order by execution_time, priority desc, task_name, task_id
            """;

    // Include version so the locking read visits the base row even when the due index covers the keys.
    // Assign slots in due order. OUTPUT itself makes no ordering guarantee.
    /**
     * Per-request lower bound for one name when snapshot reads are enabled.
     */
    private static final String FIRST_DUE = """
            declare @floor datetimeoffset(6), @name varchar(128)=?;
            select top (1) @floor=execution_time from chronel_task with(readcommitted,index(chronel_due))
            where picked=0 and paused=0 and execution_time<=@cutoff and task_name=@name
            order by execution_time;
            if @floor is null return;
            """;
    /**
     * Registry lookup with an explicitly typed ID parameter.
     */
    private static final String REGISTRY = "select task_name from chronel_registry where registry_id=cast(? as varchar(64))";
    /**
     * Captures the cutoff and creates an ordered set of keys, slots and observed versions.
     */
    private static final String GRANT_HEADER = """
            declare @cutoff datetimeoffset(6)=sysutcdatetime(), @limit int=?, @worker uniqueidentifier=?;
            declare @due table (slot int identity(1,1), name varchar(128) collate Latin1_General_100_BIN2,
                id varchar(128) collate Latin1_General_100_BIN2, version bigint);
            """;
    /**
     * Locks available keys through the due index and records the expected grant count.
     */
    private static final String SELECT_DUE = """
            insert @due (name,id,version)
            select top (@limit) task_name,task_id,version
            from chronel_task with (updlock,readpast,readcommittedlock,index(chronel_due))
            where picked=0 and paused=0 and execution_time <= @cutoff and %s
            order by execution_time,priority desc,task_name,task_id option (maxdop 1);
            declare @expected int=@@rowcount;
            """;

    // The batch binds the two keys before the owner, token and heartbeat.
    /**
     * Starts leases after locking, emits the assigned slots and fails a partial grant.
     */
    private static final String WRITE_GRANT = """
            if @expected=0 return;
            declare @heartbeat datetimeoffset(6)=sysutcdatetime();
            update t set picked=1,picked_by=@worker,last_heartbeat=@heartbeat,version=t.version+1,
                claim_token=convert(uniqueidentifier,substring(?,(d.slot-1)*36+1,36))
            output d.slot,inserted.task_name,inserted.task_id,inserted.payload,
                inserted.execution_time,inserted.consecutive_failures%s
            from @due d join chronel_task t%s on t.task_name=d.name and t.task_id=d.id and t.version=d.version
            where t.paused=0 and t.picked=0%s option (force order,loop join,maxdop 1);
            if @@rowcount<>@expected throw 50001,'Incomplete task grant',1;
            """;
    /**
     * Typed key pair and ownership token for a completion input row.
     */
    private static final String KEY_AND_TOKEN = "cast(? as varchar(128)),cast(? as varchar(128)),cast(? as uniqueidentifier)";
    // A matching non-null token already implies picked=1 (chronel_ownership). Repeating that
    // predicate on writes can drive the update from chronel_expired and lock unrelated claims.
    /**
     * Matches both key columns and the token that identifies the active attempt.
     */
    private static final String MATCH = "on t.task_name=c.name and t.task_id=c.id and t.claim_token=c.token";

    // Drive serial seeks from the sorted input. Sorting the result alone would be too late for UPDLOCK.
    /**
     * Reads matching rows with update locks driven by the sorted input slots.
     */
    private static final String LOCK_COMPLETIONS = """
            select c.slot, t.scheduled_time, t.last_heartbeat, t.recurrence
            from %s
            join chronel_task t with (updlock, forceseek) %s where t.picked=1
            order by c.slot option (force order, loop join, maxdop 1)
            """;
    /**
     * Clears ownership and installs the next due time for each recurring row.
     */
    private static final String REARM = """
            update t set last_success=?, scheduled_time=c.due, execution_time=c.due, consecutive_failures=0,
                picked=0, picked_by=null, claim_token=null, last_heartbeat=null, version=t.version+1
            from %s
            join chronel_task t %s option (force order, loop join, maxdop 1)
            """;
    /**
     * Removes completed one-time rows by matching input keys and tokens.
     */
    private static final String DELETE = """
            delete t from %s
            join chronel_task t %s option (force order, loop join, maxdop 1)
            """;

    // One stable SQL shape for every page width, including partial completion groups.
    /**
     * Typed JSON projection shared by striped completion pages of any width.
     */
    private static final String PACKED = """
            openjson(?) with (slot int '$[0]', name varchar(128) '$[1]', id varchar(128) '$[2]',
                token uniqueidentifier '$[3]', lane int '$[4]'%s) c""";
    /**
     * Adds the computed lane to the standard completion predicate.
     */
    private static final String LANE_MATCH = MATCH + " and t.lane=c.lane";
    /**
     * Locks a striped page using the supplied lane and key for each attempt.
     */
    public static final String STRIPED_LOCK = LOCK_COMPLETIONS.formatted(PACKED.formatted(""), LANE_MATCH);
    /**
     * Rearms striped recurrences using typed due times from the input page.
     */
    public static final String STRIPED_REARM = REARM.formatted(
            PACKED.formatted(", due datetimeoffset(6) '$[5]'"),
            LANE_MATCH
    );
    /**
     * Deletes matching one-time attempts in the striped layout.
     */
    public static final String STRIPED_DELETE = DELETE.formatted(PACKED.formatted(""), LANE_MATCH);

    /**
     * Keeps SQL Server statement generation independent of connection state.
     */
    private SqlServerQueries() {
    }

    /**
     * Expands the default acquisition filter with typed name parameters.
     *
     * @param nameCount positive number of selected names
     * @return the locking selection for the two-step grant
     */
    public static String lockDue(final int nameCount) {
        return LOCK_DUE.formatted(TASKS.parameters(nameCount));
    }

    /**
     * Builds a single-request grant. A snapshot lower bound is used only for a single name.
     *
     * @param nameCount     positive number of selected names
     * @param snapshotReads whether the database supports the snapshot probe
     * @return the selection, versioned update and ordered slot metadata
     */
    public static String grant(final int nameCount, final boolean snapshotReads) {
        if (snapshotReads && nameCount == 1) {
            return GRANT_HEADER + FIRST_DUE + SELECT_DUE.formatted("execution_time >= @floor and task_name=@name") + WRITE_GRANT.formatted(
                    "",
                    "",
                    ""
            );
        }
        return GRANT_HEADER + SELECT_DUE.formatted("task_name in (" + TASKS.parameters(nameCount) + ")") + WRITE_GRANT.formatted(
                "",
                "",
                ""
        );
    }

    /**
     * Selects by registry ID. In striped mode the request tries up to 32 lanes and grants from the first eligible
     * lane.
     *
     * @param striped whether the queue uses the 32-lane layout
     * @return a single request that locks, updates and returns the granted attempts
     */
    public static String registryGrant(final boolean striped) {
        if (!striped) {
            return GRANT_HEADER + SELECT_DUE.formatted("task_name in (" + REGISTRY + ")") + WRITE_GRANT.formatted(
                    "",
                    "",
                    ""
            );
        }
        // Try the other lanes in the same round trip when the starting lane is empty.
        // Coordinate the first choice across JVMs. Rotate the phase each sweep so alternating
        // registries are not permanently assigned even and odd lanes. No lane has an owner.
        return GRANT_HEADER + """
                declare @registry varchar(64)=?, @turn bigint, @lane int, @remaining int=32, @expected int=0;
                select @turn=next value for chronel_turn;
                set @lane=(@turn+(@turn/32))&31;
                while @remaining>0
                begin
                    insert @due (name,id,version)
                    select top (@limit) task_name,task_id,version
                    from chronel_task with (updlock,readpast,readcommittedlock,index(chronel_lane),forceseek)
                    where lane=@lane and picked=0 and paused=0 and execution_time <= @cutoff
                        and task_name in (select task_name from chronel_registry where registry_id=@registry)
                    order by execution_time,priority desc,task_name,task_id option (maxdop 1);
                    set @expected=@@rowcount;
                    if @expected>0 break;
                    set @lane=(@lane+1)&31;
                    set @remaining-=1;
                end;
                """ + WRITE_GRANT.formatted(",@lane", " with (index(chronel_lane))", " and t.lane=@lane");
    }

    /**
     * Restricts expiry lookup to explicitly bound names.
     *
     * @param nameCount positive number of selected names
     * @return the ordered recovery query
     */
    public static String expired(final int nameCount) {
        return expired(TASKS.parameters(nameCount));
    }

    /**
     * Chooses a registry-based expiry lookup for the installed queue layout.
     *
     * @param striped whether the queue uses the 32-lane layout
     * @return a candidate query using the lane index for striped queues
     */
    public static String expiredRegistry(final boolean striped) {
        // Without an expiry index, avoid a key lookup per row in primary-key order.
        // Recovery rechecks every candidate and its lease under a separate row lock.
        if (striped) {
            return """
                    select top (?) task_name, task_id from chronel_task with (index(chronel_lane),readpast,readcommittedlock)
                    where picked=1 and last_heartbeat <= ? and task_name in (%s)
                    order by task_name, task_id option (maxdop 1)
                    """.formatted(REGISTRY);
        }
        return expired(REGISTRY);
    }

    /**
     * Filters stale leases using a literal ownership flag so filtered indexes remain eligible.
     *
     * @param names trusted parameter list or registry subquery
     * @return the standard expiry query
     */
    private static String expired(final String names) {
        // A literal makes the optional picked=1 filtered index eligible on parameterized requests.
        return """
                select top (?) task_name, task_id from chronel_task
                where picked=1 and last_heartbeat <= ? and task_name in (%s)
                order by task_name, task_id
                """.formatted(names);
    }

    /**
     * Associates slots with typed input tuples before taking completion locks.
     *
     * @param count number of rows represented in the statement
     * @return the lock query for one standard page
     * @throws IllegalArgumentException if the count is below one
     */
    public static String lockCompletions(final int count) {
        if (count < 1) {
            throw new IllegalArgumentException("Expected at least one claim");
        }
        final var values = new StringBuilder();
        for (int slot = 0; slot < count; slot++) {
            if (slot > 0) {
                values.append(',');
            }
            values.append('(').append(slot).append(',').append(KEY_AND_TOKEN).append(')');
        }
        return LOCK_COMPLETIONS.formatted("(values " + values + ") as c(slot,name,id,token)", MATCH);
    }

    /**
     * Builds a values table including the next due time of each successful recurrence.
     *
     * @param count number of rows represented in the statement
     * @return the update for one standard page
     * @throws IllegalArgumentException if the count is below one
     */
    public static String rearm(final int count) {
        return REARM.formatted(
                "(values " + StandardSql.repeat(
                        "(" + KEY_AND_TOKEN + ",cast(? as datetimeoffset(6)))",
                        count
                ) + ") as c(name,id,token,due)", MATCH
        );
    }

    /**
     * Builds a values table containing keys and tokens of completed one-time attempts.
     *
     * @param count number of rows represented in the statement
     * @return the deletion for one standard page
     * @throws IllegalArgumentException if the count is below one
     */
    public static String delete(final int count) {
        return DELETE.formatted(
                "(values " + StandardSql.repeat(
                        "(" + KEY_AND_TOKEN + ")",
                        count
                ) + ") as c(name,id,token)", MATCH
        );
    }
}
