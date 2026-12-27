package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import io.github.robsonkades.uuidv7.UUIDv7;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;

import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.StandardSql;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.TaskKeySql;

/**
 * JDBC operations shared across dialects. All locks are held by the caller's transaction.
 */
abstract class JdbcTaskGateway implements TaskGateway {
    /**
     * Maps the five acquisition columns and assigns a fresh UUIDv7 token before the grant write.
     */
    final RowMapper<Claim> claimMapper = (row, index) -> readClaim(row, -1);

    /**
     * Reads the common projection without recomputing lane placement from the task ID.
     *
     * @param row current acquisition row
     * @param lane selected physical lane, or -1 on ordinary queues
     * @return a claim with a new token
     * @throws SQLException if a column cannot be read
     */
    final Claim readClaim(final ResultSet row, final int lane) throws SQLException {
        return new Claim(
                new TaskKey(row.getString(1), row.getString(2)),
                UUIDv7.randomUUID(),
                row.getString(3),
                Objects.requireNonNull(readTime(row, 4)),
                row.getInt(5),
                lane
        );
    }

    /**
     * Queue template without a global result cap.
     */
    final JdbcTemplate jdbc;
    /**
     * Immutable selection of locally executable task names.
     */
    final Set<String> names;
    /**
     * Indexed name snapshot, absent when queries supply names directly.
     */
    final @Nullable Membership membership;
    /**
     * Dialect-specific key comparisons and versioned state transitions.
     */
    private final TaskKeySql statements;
    /**
     * Publication strategy for indexed membership, absent for direct name filters.
     */
    private final Membership.@Nullable Dialect dialect;

    /**
     * Uses the standard key statements and an explicit name filter.
     *
     * @param jdbc  JDBC template for the queue data source
     * @param names task names visible to this selection
     */
    JdbcTaskGateway(final JdbcTemplate jdbc, final Set<String> names) {
        this(jdbc, names, StandardSql.TASKS, null);
    }

    /**
     * Captures the selection and prepares its optional membership before polling.
     *
     * @param jdbc       JDBC template for the queue data source
     * @param names      task names visible to this selection
     * @param statements key operations with dialect-specific locking
     * @param dialect    registry publication strategy, or {@code null} for direct name filtering
     */
    JdbcTaskGateway(
            final JdbcTemplate jdbc,
            final Set<String> names,
            final TaskKeySql statements,
            final Membership.@Nullable Dialect dialect
    ) {
        this.jdbc = TaskJdbc.forTaskBatches(jdbc);
        this.names = Set.copyOf(names);
        this.statements = statements;
        this.dialect = dialect;
        membership = dialect == null ? null : Membership.of(this.names);
    }

    /**
     * Checks batch cardinality and accepts one affected row or JDBC success without a count.
     *
     * @param counts   driver results in batch order
     * @param expected number of claims sent
     * @throws org.springframework.dao.DataIntegrityViolationException for missing or unsuccessful updates
     */
    static void verifyWrites(final int[] counts, final int expected) {
        if (counts.length != expected) {
            throw new DataIntegrityViolationException("Incomplete claim batch");
        }
        for (final var count : counts) {
            if (count != 1 && count != Statement.SUCCESS_NO_INFO) {
                throw new DataIntegrityViolationException("Expected one locked row per claim, got " + count);
            }
        }
    }

    @Override
    public final void prepareWorker() {
        if (membership != null) {
            membership.publish(jdbc, Objects.requireNonNull(dialect));
        }
    }

    /**
     * Binds one registry ID or all selected names in parameter order.
     *
     * @param ps    statement receiving the parameters
     * @param index one-based position of the first parameter
     * @return the next free one-based parameter index
     * @throws SQLException if the JDBC operation fails
     */
    final int bindNames(final PreparedStatement ps, final int index) throws SQLException {
        if (membership != null) {
            ps.setString(index, membership.id());
            return index + 1;
        }
        var next = index;
        for (final var name : names) {
            ps.setString(next++, name);
        }
        return next;
    }

    /**
     * Converts an instant to the dialect's JDBC timestamp representation.
     *
     * @param time instant on the scheduling clock
     * @return the value to bind
     */
    Object timestamp(final Instant time) {
        return Timestamp.from(time);
    }

    /**
     * Reads a possibly absent timestamp using the dialect's time mapping.
     *
     * @param row   result positioned on a task
     * @param index one-based column number
     * @return the represented instant or {@code null} for SQL NULL
     * @throws SQLException if the JDBC operation fails
     */
    @Nullable Instant readTime(final ResultSet row, final int index) throws SQLException {
        final var time = row.getTimestamp(index);
        return time == null ? null : time.toInstant();
    }

    /**
     * Adapts a worker ID or claim token to the database UUID representation.
     *
     * @param value worker identity or attempt token
     * @return the driver-compatible value
     */
    Object token(final UUID value) {
        return value;
    }

    /**
     * Binds the serialized payload at the third insert parameter. SQL Server uses a Unicode binding.
     *
     * @param ps      statement receiving the parameters
     * @param payload JSON stored for this instance
     * @throws SQLException if the JDBC operation fails
     */
    void bindPayload(final PreparedStatement ps, final String payload) throws SQLException {
        ps.setString(3, payload);
    }

    // Keep lock acquisition and lease start in the same order for every dialect.
    @Override
    public final List<Claim> acquire(final UUID worker, final int limit) {
        if (names.isEmpty() || limit <= 0) {
            return List.of();
        }
        TaskJdbc.requireTransaction(jdbc);
        return acquireLocked(worker, limit);
    }

    /**
     * Locks due rows before taking the second clock reading that starts their leases.
     *
     * @param worker identifier of the acquiring worker
     * @param limit  maximum number of rows to select
     * @return the attempts granted in this transaction
     */
    List<Claim> acquireLocked(final UUID worker, final int limit) {
        final var claims = lockDue(now(), limit);
        if (!claims.isEmpty()) {
            markLockedRows(worker, claims, now());
        }
        return claims;
    }

    /**
     * Selects and locks eligible rows in the active transaction.
     *
     * @param cutoff latest eligible execution time
     * @param limit  maximum number of rows to select
     * @return attempts with fresh tokens awaiting the grant write
     */
    abstract List<Claim> lockDue(final Instant cutoff, final int limit);

    /**
     * Persists the worker, per-attempt tokens and shared lease start for the locked page.
     *
     * @param worker    identifier of the acquiring worker
     * @param claims    attempts from one acquisition
     * @param heartbeat database time marking the last known ownership
     */
    abstract void markLockedRows(final UUID worker, final List<Claim> claims, final Instant heartbeat);

    @Override
    public QueueCounts queueCounts() {
        return jdbc.queryForObject(
                StandardSql.QUEUE_COUNTS,
                (row, index) -> new QueueCounts(row.getLong(1), row.getLong(2), row.getLong(3)),
                false,
                false,
                false,
                false,
                timestamp(now()),
                true
        );
    }

    @Override
    public void insert(
            final TaskKey key,
            final String payload,
            final Instant when,
            final int priority,
            final @Nullable String recurrence
    ) {
        TaskJdbc.requireTransaction(jdbc);
        final var time = timestamp(Objects.requireNonNull(when, "when"));
        jdbc.update(
                StandardSql.INSERT, ps -> {
                    ps.setString(1, key.name());
                    ps.setString(2, key.id());
                    bindPayload(ps, payload);
                    ps.setObject(4, time);
                    ps.setObject(5, time);
                    ps.setInt(6, priority);
                    ps.setBoolean(7, false);
                    ps.setBoolean(8, false);
                    ps.setString(9, recurrence);
                }
        );
    }

    @Override
    public boolean pause(final TaskKey key) {
        final var task = lock(key);
        if (task == null) {
            return false;
        }
        if (!task.paused()) {
            write(task, statements.setPaused, true, task.failures());
        }
        return true;
    }

    @Override
    public boolean resume(final TaskKey key, final int maxAttempts) {
        final var task = lock(key);
        if (task == null) {
            return false;
        }
        if (task.paused()) {
            write(task, statements.setPaused, false, task.failures() >= maxAttempts ? 0 : task.failures());
        }
        return true;
    }

    @Override
    public boolean exists(final TaskKey key) {
        return !jdbc.queryForList(statements.exists, Integer.class, key.name(), key.id()).isEmpty();
    }

    @Override
    public Set<String> registered(final List<String> names) {
        if (names.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.queryForList(statements.registered(names.size()), String.class, names.toArray()));
    }

    @Override
    public @Nullable LockedTask lock(final TaskKey key) {
        TaskJdbc.requireTransaction(jdbc);
        return jdbc.query(statements.lock, state(key), key.name(), key.id());
    }

    @Override
    public @Nullable LockedTask lock(final Claim claim) {
        TaskJdbc.requireTransaction(jdbc);
        final var key = claim.key();
        return jdbc.query(statements.lockClaim, state(key), key.name(), key.id(), token(claim.token()));
    }

    /**
     * Maps the shared lock projection while retaining the key supplied by the caller.
     *
     * @param key definition name and instance ID
     * @return an extractor returning {@code null} for a missing row
     */
    private ResultSetExtractor<@Nullable LockedTask> state(final TaskKey key) {
        return row -> {
            if (!row.next()) {
                return null;
            }
            return new LockedTask(
                    key,
                    Objects.requireNonNull(readTime(row, 1)),
                    row.getBoolean(2),
                    row.getInt(3),
                    readTime(row, 4),
                    row.getLong(5),
                    row.getString(6)
            );
        };
    }

    @Override
    public List<TaskKey> expired(final Instant cutoff, final int limit) {
        if (names.isEmpty()) {
            return List.of();
        }
        final var sql = membership == null ? statements.expired(names.size()) : statements.expiredRegistry();
        return jdbc.query(
                sql, ps -> {
                    ps.setMaxRows(limit);
                    ps.setBoolean(1, true);
                    ps.setObject(2, timestamp(cutoff));
                    bindNames(ps, 3);
                }, (row, index) -> new TaskKey(row.getString(1), row.getString(2))
        );
    }

    @Override
    public void renew(final LockedTask task, final Instant now) {
        write(task, statements.heartbeat, timestamp(now));
    }

    @Override
    public void release(final LockedTask task) {
        write(task, statements.release, false);
    }

    @Override
    public void remove(final LockedTask task) {
        write(task, statements.delete);
    }

    @Override
    public void retry(final LockedTask task, final Instant now, final Instant next) {
        write(task, statements.retry, timestamp(now), timestamp(next), task.failures() + 1, false);
    }

    @Override
    public void exhaust(final LockedTask task, final Instant now) {
        write(task, statements.exhausted, timestamp(now), true, task.failures() + 1, false);
    }

    @Override
    public void advance(final LockedTask task, final Instant now, final Instant next, final boolean success) {
        final var time = timestamp(next);
        write(task, success ? statements.succeed : statements.skipFailed, timestamp(now), time, time, false);
    }

    /**
     * Appends the locked key and expected version after the transition parameters.
     *
     * @param task   state read under the row lock
     * @param sql    conditional update or deletion
     * @param values transition-specific parameters preceding the key
     * @throws org.springframework.dao.OptimisticLockingFailureException if exactly one row was not changed
     */
    private void write(final LockedTask task, final String sql, final Object... values) {
        final var changed = jdbc.update(
                sql, ps -> {
                    int index = 1;
                    for (final var value : values) {
                        ps.setObject(index++, value);
                    }
                    ps.setString(index++, task.key().name());
                    ps.setString(index++, task.key().id());
                    ps.setLong(index, task.version());
                }
        );
        if (changed != 1) {
            throw new OptimisticLockingFailureException("Locked task changed during update: " + task.key());
        }
    }
}
