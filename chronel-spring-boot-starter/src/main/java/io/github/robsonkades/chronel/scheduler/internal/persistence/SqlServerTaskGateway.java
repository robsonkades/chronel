package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import io.github.robsonkades.uuidv7.UUIDv7;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCallback;
import org.springframework.jdbc.core.RowCallbackHandler;

import io.github.robsonkades.chronel.scheduler.ChronelProperties.Acquisition;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.SqlServerQueries;

/**
 * SQL Server gateway with ordered locking reads or single-request grants. Completion checks ownership in key order
 * before applying paged writes.
 */
final class SqlServerTaskGateway extends JdbcTaskGateway implements TaskGateway.Batch {
    /**
     * Seven-digit instant format for JSON table conversion on striped writes.
     */
    private static final DateTimeFormatter SQL_TIME = new DateTimeFormatterBuilder().appendInstant(7).toFormatter();
    /**
     * Maximum number of speculative ownership tokens for one grant request.
     */
    private static final int MAX_GRANT = 512;
    /**
     * Completion page limit selected for the active statement format.
     */
    private final int pageSize;
    /**
     * Mode retained when narrowing the gateway to a scheduler pool.
     */
    private final Acquisition acquisition;
    /**
     * Whether the output path can probe a single name under snapshot reads.
     */
    private final boolean snapshotReads;
    /**
     * Uses the lane from the grant for all subsequent JSON completion statements.
     */
    private final boolean striped;
    /**
     * Ordered locking read for the default two-step grant.
     */
    private final String select;
    /**
     * Combined selection and update request, absent for default acquisition or no names.
     */
    private final @Nullable String grant;
    /** Advisory page size only. A racing update cannot change eligibility or reuse a token. */
    private volatile int grantHint = MAX_GRANT;

    /**
     * Uses the standard SQL Server selection and JDBC batch grant.
     *
     * @param jdbc  JDBC template for the queue data source
     * @param names task names visible to this selection
     */
    SqlServerTaskGateway(final JdbcTemplate jdbc, final Set<String> names) {
        this(jdbc, names, Acquisition.AUTO, false);
    }

    /**
     * Configures the grant request, name selection and completion page size.
     *
     * @param jdbc          JDBC template for the queue data source
     * @param names         task names visible to this selection
     * @param acquisition   configured acquisition mode
     * @param snapshotReads whether the snapshot-based single-name probe is available
     */
    SqlServerTaskGateway(
            final JdbcTemplate jdbc,
            final Set<String> names,
            final Acquisition acquisition,
            final boolean snapshotReads
    ) {
        super(
                jdbc,
                names,
                SqlServerQueries.TASKS,
                acquisition == Acquisition.REGISTRY || acquisition == Acquisition.SQLSERVER_STRIPED ? Membership.Dialect.SQL_SERVER : null
        );
        this.acquisition = acquisition;
        this.snapshotReads = snapshotReads;
        striped = acquisition == Acquisition.SQLSERVER_STRIPED;
        select = names.isEmpty() ? "" : SqlServerQueries.lockDue(names.size());
        grant = names.isEmpty() ? null : switch (acquisition) {
            case REGISTRY, SQLSERVER_STRIPED -> SqlServerQueries.registryGrant(striped);
            case SQLSERVER_OUTPUT -> SqlServerQueries.grant(names.size(), snapshotReads);
            default -> null;
        };
        pageSize = striped ? MAX_GRANT : grant != null ? 256 : 128;
    }

    /**
     * Appends the slot, key, token and selected lane while leaving room for an optional due time.
     *
     * @param data   JSON page being assembled
     * @param slot   zero-based position in the page
     * @param claim  attempt identified by its key and ownership token
     */
    private static void appendClaim(
            final StringBuilder data,
            final int slot,
            final Claim claim
    ) {
        if (slot > 0) {
            data.append(',');
        }
        data
                .append('[')
                .append(slot)
                .append(",\"")
                .append(claim.key().name())
                .append("\",\"")
                .append(claim.key().id())
                .append("\",\"")
                .append(claim.token())
                .append("\",")
                .append(claim.lane());
    }

    @Override
    public TaskGateway forNames(final Set<String> names) {
        return new SqlServerTaskGateway(jdbc, names, acquisition, snapshotReads);
    }

    @Override
    public Instant now() {
        return jdbc.queryForObject(
                SqlServerQueries.CLOCK,
                (row, index) -> row.getObject(1, LocalDateTime.class).toInstant(ZoneOffset.UTC)
        );
    }

    @Override
    OffsetDateTime timestamp(final Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    @Override
    @Nullable Instant readTime(final ResultSet row, final int index) throws SQLException {
        final var value = row.getObject(index, OffsetDateTime.class);
        return row.wasNull() ? null : value.toInstant();
    }

    @Override
    String token(final UUID value) {
        return value.toString();
    }

    @Override
    void bindPayload(final PreparedStatement ps, final String payload) throws SQLException {
        ps.setNString(3, payload);
    }

    @Override
    List<Claim> acquireLocked(final UUID worker, final int limit) {
        if (grant == null) {
            return super.acquireLocked(worker, limit);
        }
        // Bound speculative tokens even if the configured worker count is very large.
        final var size = Math.min(limit, grantHint);
        return jdbc.execute(
                grant, (PreparedStatementCallback<List<Claim>>) ps -> {
                    ps.setInt(1, size);
                    ps.setString(2, token(worker));
                    final var index = bindNames(ps, 3);
                    final var tokens = new UUID[size];
                    final var encoded = new StringBuilder(36 * size);
                    for (int i = 0; i < size; i++) {
                        tokens[i] = UUIDv7.randomUUID();
                        encoded.append(tokens[i]);
                    }
                    ps.setString(index, encoded.toString());
                    final var claims = readGrants(ps, tokens);
                    // An explicit single-row request tells us nothing about demand for larger pages.
                    if (claims.size() == size) {
                        grantHint = MAX_GRANT;
                    } else if (limit > 1) {
                        grantHint = Math.max(1, Math.min(MAX_GRANT, claims.size() * 2));
                    }
                    return claims;
                }
        );
    }

    /**
     * Drains all JDBC results so errors after OUTPUT are observed and restores the selection order using returned
     * slots.
     *
     * @param ps     statement receiving the parameters
     * @param tokens preallocated tokens indexed by selection slot
     * @return claims in grant order
     * @throws org.springframework.dao.DataIntegrityViolationException for duplicate or out-of-range slots
     * @throws SQLException                                            if the JDBC operation fails
     */
    private List<Claim> readGrants(final PreparedStatement ps, final UUID[] tokens) throws SQLException {
        final var claims = new Claim[tokens.length];
        int count = 0;
        // Consume all results, including update counts and any server error after OUTPUT.
        for (boolean rows = ps.execute(); rows || ps.getUpdateCount() != -1; rows = ps.getMoreResults()) {
            if (rows) {
                try (var result = ps.getResultSet()) {
                    while (result.next()) {
                        final var slot = result.getInt(1) - 1;
                        if (slot < 0 || slot >= tokens.length || claims[slot] != null) {
                            throw new DataIntegrityViolationException("Invalid grant slot");
                        }
                        claims[slot] = new Claim(
                                new TaskKey(result.getString(2), result.getString(3)),
                                tokens[slot],
                                result.getString(4),
                                Objects.requireNonNull(readTime(result, 5)),
                                result.getInt(6),
                                striped ? result.getInt(7) : -1
                        );
                        count++;
                    }
                }
            }
        }
        return List.copyOf(Arrays.asList(claims).subList(0, count));
    }

    @Override
    public List<TaskKey> expired(final Instant cutoff, final int limit) {
        if (grant == null) {
            return super.expired(cutoff, limit);
        }
        final var sql = membership == null ? SqlServerQueries.expired(names.size()) : SqlServerQueries.expiredRegistry(
                striped);
        return jdbc.query(
                sql, ps -> {
                    ps.setInt(1, limit);
                    ps.setObject(2, timestamp(cutoff));
                    bindNames(ps, 3);
                }, (row, index) -> new TaskKey(row.getString(1), row.getString(2))
        );
    }

    @Override
    List<Claim> lockDue(final Instant cutoff, final int limit) {
        return jdbc.query(
                select, ps -> {
                    ps.setInt(1, limit);
                    ps.setObject(2, timestamp(cutoff));
                    bindNames(ps, 3);
                }, claimMapper
        );
    }

    @Override
    void markLockedRows(final UUID worker, final List<Claim> claims, final Instant heartbeat) {
        final var owner = token(worker);
        final var utc = timestamp(heartbeat);
        final var batch = TaskJdbc.batch(
                claims, (ps, claim) -> {
                    ps.setString(1, claim.key().name());
                    ps.setString(2, claim.key().id());
                    ps.setString(3, owner);
                    ps.setString(4, token(claim.token()));
                    ps.setObject(5, utc);
                }
        );
        verifyWrites(jdbc.batchUpdate(SqlServerQueries.MARK_CLAIM, batch), claims.size());
    }

    @Override
    public Optional<Batch> batch() {
        return Optional.of(this);
    }

    @Override
    public List<Locked> lockAll(final List<Claim> claims) {
        TaskJdbc.requireTransaction(jdbc);
        // ASCII identifiers sort in the same order as the BIN2 primary key, including across pages.
        final var sorted = claims
                .stream()
                .sorted(Comparator.comparing((final Claim c) -> c.key().name()).thenComparing(c -> c.key().id()))
                .toList();
        final var locked = new ArrayList<Locked>(claims.size());
        for (int from = 0; from < sorted.size(); from += pageSize) {
            final var rows = sorted.subList(from, Math.min(from + pageSize, sorted.size()));
            final var sql = striped ? SqlServerQueries.STRIPED_LOCK : SqlServerQueries.lockCompletions(rows.size());
            jdbc.query(
                    sql,
                    ps -> bindClaims(ps, rows),
                    (RowCallbackHandler) row -> locked.add(new Locked(
                            rows.get(row.getInt(1)),
                            Objects.requireNonNull(readTime(row, 2)),
                            Objects.requireNonNull(readTime(row, 3)),
                            row.getString(4)
                    ))
            );
        }
        return locked;
    }

    @Override
    public void rearm(final List<Rearm> rearm, final Instant now) {
        if (striped) {
            TaskJdbc.updatePages(
                    rearm, pageSize, rows -> jdbc.update(
                            SqlServerQueries.STRIPED_REARM, ps -> {
                                ps.setObject(1, timestamp(now));
                                final var data = new StringBuilder(rows.size() * 130).append('[');
                                int slot = 0;
                                for (final var row : rows) {
                                    appendClaim(data, slot++, row.claim());
                                    data.append(",\"").append(SQL_TIME.format(row.due())).append("\"]");
                                }
                                ps.setString(2, data.append(']').toString());
                            }
                    )
            );
            return;
        }
        TaskJdbc.updatePages(
                rearm, pageSize, rows -> jdbc.update(
                        SqlServerQueries.rearm(rows.size()), ps -> {
                            ps.setObject(1, timestamp(now));
                            int index = 2;
                            for (final var row : rows) {
                                index = bind(ps, index, row.claim());
                                ps.setObject(index++, timestamp(row.due()));
                            }
                        }
                )
        );
    }

    @Override
    public void delete(final List<Claim> delete) {
        TaskJdbc.updatePages(
                delete,
                pageSize,
                rows -> jdbc.update(
                        striped ? SqlServerQueries.STRIPED_DELETE : SqlServerQueries.delete(rows.size()),
                        ps -> bindClaims(ps, rows)
                )
        );
    }

    // TaskKey validates both strings against an ASCII alphabet without JSON metacharacters.
    // No user payload or recurrence text is part of this parameter.

    /**
     * Binds a completion page as typed parameters or one JSON array for striped queues.
     *
     * @param ps   statement receiving the parameters
     * @param rows claims in lock order
     * @throws SQLException if the JDBC operation fails
     */
    private void bindClaims(final PreparedStatement ps, final List<Claim> rows) throws SQLException {
        if (striped) {
            final var data = new StringBuilder(rows.size() * 100).append('[');
            int slot = 0;
            for (final var claim : rows) {
                appendClaim(data, slot++, claim);
                data.append(']');
            }
            ps.setString(1, data.append(']').toString());
            return;
        }
        int index = 1;
        for (final var claim : rows) {
            index = bind(ps, index, claim);
        }
    }

    /**
     * Binds two ASCII identifiers and a UUID string in completion statement order.
     *
     * @param ps    statement receiving the parameters
     * @param index one-based position of the first parameter
     * @param claim attempt identified by its key and ownership token
     * @return the next free parameter index
     * @throws SQLException if the JDBC operation fails
     */
    private int bind(final PreparedStatement ps, final int index, final Claim claim) throws SQLException {
        ps.setString(index, claim.key().name());
        ps.setString(index + 1, claim.key().id());
        ps.setString(index + 2, token(claim.token()));
        return index + 3;
    }
}
