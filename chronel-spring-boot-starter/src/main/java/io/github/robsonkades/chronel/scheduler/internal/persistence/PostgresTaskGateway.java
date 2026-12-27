package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.PostgresQueries;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.StandardSql;

/**
 * PostgreSQL gateway using skip-locked reads and parameterized values tables for grants and grouped completion.
 */
final class PostgresTaskGateway extends JdbcTaskGateway implements TaskGateway.Batch {
    // Four bind parameters per row in the widest statement.
    /**
     * Page limit accounting for up to four parameters per row.
     */
    static final int MAX_ROWS = 8192;
    /**
     * Selection and expiry queries built from the same membership snapshot.
     */
    private final PostgresQueries.Selection queries;

    /**
     * Builds one immutable pair of queries for the selected definitions.
     *
     * @param jdbc  JDBC template for the queue data source
     * @param names task names visible to this selection
     * @param join  whether to filter by registry ID
     */
    PostgresTaskGateway(final JdbcTemplate jdbc, final Set<String> names, final boolean join) {
        super(jdbc, names, StandardSql.TASKS, join ? Membership.Dialect.POSTGRES : null);
        queries = PostgresQueries.selection(this.names, join);
    }

    /**
     * Binds a task name, ID and native UUID token in values-table order.
     *
     * @param ps    statement receiving the parameters
     * @param index one-based position of the first parameter
     * @param claim attempt identified by its key and ownership token
     * @return the next free parameter index
     * @throws SQLException if the JDBC operation fails
     */
    private static int bind(final PreparedStatement ps, final int index, final Claim claim) throws SQLException {
        ps.setString(index, claim.key().name());
        ps.setString(index + 1, claim.key().id());
        ps.setObject(index + 2, claim.token());
        return index + 3;
    }

    @Override
    public TaskGateway forNames(final Set<String> names) {
        return new PostgresTaskGateway(jdbc, names, membership != null);
    }

    @Override
    public Instant now() {
        return jdbc.queryForObject(PostgresQueries.CLOCK, (row, index) -> row.getTimestamp(1).toInstant());
    }

    @Override
    public Optional<Batch> batch() {
        return Optional.of(this);
    }

    @Override
    public List<TaskKey> expired(final Instant cutoff, final int limit) {
        final RowMapper<TaskKey> mapper = (row, index) -> new TaskKey(row.getString(1), row.getString(2));
        final var timestamp = Timestamp.from(cutoff);
        return membership == null ? jdbc.query(
                queries.expired(),
                mapper,
                timestamp,
                limit
        ) : jdbc.query(queries.expired(), mapper, membership.id(), timestamp, limit);
    }

    @Override
    List<Claim> lockDue(final Instant cutoff, final int limit) {
        final var timestamp = Timestamp.from(cutoff);
        return membership == null ? jdbc.query(
                queries.lockDue(),
                claimMapper,
                timestamp,
                limit
        ) : jdbc.query(queries.lockDue(), claimMapper, membership.id(), timestamp, limit);
    }

    @Override
    void markLockedRows(final UUID worker, final List<Claim> claims, final Instant heartbeat) {
        TaskJdbc.updatePages(
                claims, MAX_ROWS, rows -> jdbc.update(
                        PostgresQueries.markClaims(rows.size()), ps -> {
                            ps.setObject(1, worker);
                            ps.setTimestamp(2, Timestamp.from(heartbeat));
                            int index = 3;
                            for (final var claim : rows) {
                                index = bind(ps, index, claim);
                            }
                        }
                )
        );
    }

    @Override
    public List<Locked> lockAll(final List<Claim> claims) {
        TaskJdbc.requireTransaction(jdbc);
        // Preserve global key order when a single lock query cannot hold the entire batch.
        final var ordered = claims.size() > MAX_ROWS ? claims
                .stream()
                .sorted(Comparator.comparing((final Claim c) -> c.key().name()).thenComparing(c -> c.key().id()))
                .toList() : claims;
        final var locked = new ArrayList<Locked>(ordered.size());
        for (int from = 0; from < ordered.size(); from += MAX_ROWS) {
            final var rows = ordered.subList(from, Math.min(from + MAX_ROWS, ordered.size()));
            jdbc.query(
                    PostgresQueries.lockCompletions(rows.size()),
                    ps -> {
                        int index = 1;
                        for (final var claim : rows) {
                            index = bind(ps, index, claim);
                        }
                    },
                    (RowCallbackHandler) row -> locked.add(new Locked(
                            rows.get(row.getInt(1)),
                            row.getTimestamp(2).toInstant(),
                            row.getTimestamp(3).toInstant(),
                            row.getString(4)
                    ))
            );
        }
        return locked;
    }

    @Override
    public void rearm(final List<Rearm> rearm, final Instant now) {
        TaskJdbc.updatePages(
                rearm, MAX_ROWS, rows -> jdbc.update(
                        PostgresQueries.rearm(rows.size()), ps -> {
                            ps.setTimestamp(1, Timestamp.from(now));
                            int index = 2;
                            for (final var row : rows) {
                                index = bind(ps, index, row.claim());
                                ps.setObject(index++, row.due().atOffset(ZoneOffset.UTC));
                            }
                        }
                )
        );
    }

    @Override
    public void delete(final List<Claim> delete) {
        TaskJdbc.updatePages(
                delete, MAX_ROWS, rows -> jdbc.update(
                        PostgresQueries.delete(rows.size()), ps -> {
                            int index = 1;
                            for (final var claim : rows) {
                                index = bind(ps, index, claim);
                            }
                        }
                )
        );
    }
}
