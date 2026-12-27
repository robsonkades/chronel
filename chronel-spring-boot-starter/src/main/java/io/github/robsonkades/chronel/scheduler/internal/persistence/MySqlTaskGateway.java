package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.MySqlQueries;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.StandardSql;

/**
 * InnoDB gateway using UTC timestamps and binary UUIDs. The striped layout grants one lane per poll and supports
 * grouped completion using JSON tables.
 */
final class MySqlTaskGateway extends JdbcTaskGateway implements TaskGateway.Batch {
    /**
     * Maximum page size for a striped grant or completion.
     */
    private static final int PAGE_SIZE = 512;
    /**
     * UTC timestamp format with microsecond precision for packed recurrence updates.
     */
    private static final DateTimeFormatter DATETIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSS");
    /**
     * Whether acquisition uses the 32-lane primary key.
     */
    private final boolean striped;
    // Shared by pollers of this registry only. A stale hint can cost a probe, never a grant.
    /**
     * Ordered locking query for the standard layout.
     */
    private final String select;
    /**
     * Hint to probe the whole registry before scanning individual lanes on an idle queue.
     */
    private volatile boolean idle = true;

    /**
     * Selects the standard InnoDB layout with direct name filtering.
     *
     * @param jdbc  JDBC template for the queue data source
     * @param names task names visible to this selection
     */
    MySqlTaskGateway(final JdbcTemplate jdbc, final Set<String> names) {
        this(jdbc, names, false, false);
    }

    /**
     * Prepares the name filter and optional striped acquisition path.
     *
     * @param jdbc     JDBC template for the queue data source
     * @param names    task names visible to this selection
     * @param registry whether to publish indexed membership, required for striped mode
     * @param striped  whether the queue uses the 32-lane layout
     */
    MySqlTaskGateway(final JdbcTemplate jdbc, final Set<String> names, final boolean registry, final boolean striped) {
        super(jdbc, names, StandardSql.TASKS, registry ? Membership.Dialect.MYSQL : null);
        this.striped = striped;
        select = names.isEmpty() ? "" : MySqlQueries.lockDue(names.size(), registry);
    }

    /**
     * Shifts the starting phase after each sweep so alternating polls can visit both even and odd lanes.
     *
     * @param turn server counter hint
     * @return a starting lane from 0 through 31
     */
    static int firstLane(final int turn) {
        return (turn + (turn >>> 5)) & 31;
    }

    /**
     * Encodes a page of keys and tokens for a single JSON table parameter.
     *
     * @param claims attempts from one acquisition
     * @return the JSON array in input order
     */
    private static String packed(final List<Claim> claims) {
        final var data = new StringBuilder(claims.size() * 96).append('[');
        for (final var claim : claims) {
            appendClaim(data, claim);
            data.append(']');
        }
        return data.append(']').toString();
    }

    /**
     * Opens a claim tuple without its closing bracket so a caller can append a due time.
     *
     * @param data  JSON page being assembled
     * @param claim attempt identified by its key and ownership token
     */
    private static void appendClaim(final StringBuilder data, final Claim claim) {
        if (data.length() > 1) {
            data.append(',');
        }
        data
                .append("[\"")
                .append(claim.key().name())
                .append("\",\"")
                .append(claim.key().id())
                .append("\",\"")
                .append(claim.token())
                .append('"')
                .append(',')
                .append(claim.lane());
    }

    @Override
    public TaskGateway forNames(final Set<String> names) {
        return new MySqlTaskGateway(jdbc, names, membership != null, striped);
    }

    @Override
    public Instant now() {
        return jdbc.queryForObject(
                MySqlQueries.CLOCK,
                (row, index) -> row.getObject(1, LocalDateTime.class).toInstant(ZoneOffset.UTC)
        );
    }

    @Override
    LocalDateTime timestamp(final Instant time) {
        return LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    @Override
    @Nullable Instant readTime(final ResultSet row, final int index) throws SQLException {
        final var value = row.getObject(index, LocalDateTime.class);
        return row.wasNull() ? null : value.toInstant(ZoneOffset.UTC);
    }

    // Shift the phase after each sweep, so alternating registries visit both even and odd lanes.

    @Override
    byte[] token(final UUID value) {
        return ByteBuffer
                .allocate(16)
                .putLong(value.getMostSignificantBits())
                .putLong(value.getLeastSignificantBits())
                .array();
    }

    @Override
    List<Claim> acquireLocked(final UUID worker, final int limit) {
        if (!striped) {
            return super.acquireLocked(worker, limit);
        }
        // Only a starting hint. Other sessions may consume values and a restart can reset the counter.
        // No task identity, ownership token or scheduling decision depends on its uniqueness.
        final var probed = idle;
        if (probed && !hasDue()) {
            return List.of();
        }
        final var start = firstLane(Objects.requireNonNull(jdbc.queryForObject(MySqlQueries.TURN, Integer.class)));
        for (int i = 0; i < 32; i++) {
            final var range = (start + i) & 31;
            final var claims = jdbc.query(
                    MySqlQueries.STRIPED_DUE, ps -> {
                        ps.setInt(1, range);
                        bindNames(ps, 2);
                        ps.setInt(3, Math.min(limit, PAGE_SIZE));
                    }, (row, index) -> readClaim(row, range)
            );
            if (!claims.isEmpty()) {
                // UTC_TIMESTAMP is evaluated at the start of the statement after the locking read.
                TaskJdbc.updatePages(
                        claims,
                        PAGE_SIZE,
                        rows -> jdbc.update(MySqlQueries.GRANT, packed(rows), token(worker))
                );
                idle = false;
                return claims;
            }
            if (!probed && i == 0 && !hasDue()) {
                break;
            }
        }
        idle = true;
        return List.of();
    }

    /**
     * Probes eligibility before continuing an expensive lane search. Ownership is still decided under lock.
     *
     * @return whether any registered task appears due
     */
    private boolean hasDue() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                MySqlQueries.HAS_DUE,
                Boolean.class,
                Objects.requireNonNull(membership).id()
        ));
    }

    @Override
    List<Claim> lockDue(final Instant cutoff, final int limit) {
        return jdbc.query(
                select, ps -> {
                    ps.setObject(1, timestamp(cutoff));
                    final var index = bindNames(ps, 2);
                    ps.setInt(index, limit);
                }, claimMapper
        );
    }

    @Override
    void markLockedRows(final UUID worker, final List<Claim> claims, final Instant heartbeat) {
        final var owner = token(worker);
        final var utc = timestamp(heartbeat);
        final var batch = TaskJdbc.batch(
                claims, (ps, claim) -> {
                    ps.setBytes(1, owner);
                    ps.setBytes(2, token(claim.token()));
                    ps.setObject(3, utc);
                    ps.setString(4, claim.key().name());
                    ps.setString(5, claim.key().id());
                }
        );
        verifyWrites(jdbc.batchUpdate(MySqlQueries.MARK_CLAIM, batch), claims.size());
    }

    @Override
    public Optional<Batch> batch() {
        return striped ? Optional.of(this) : Optional.empty();
    }

    @Override
    public List<Locked> lockAll(final List<Claim> claims) {
        TaskJdbc.requireTransaction(jdbc);
        final var sorted = claims
                .stream()
                .sorted(Comparator.comparing((final Claim c) -> c.key().name()).thenComparing(c -> c.key().id()))
                .toList();
        final var locked = new ArrayList<Locked>(claims.size());
        for (int from = 0; from < sorted.size(); from += PAGE_SIZE) {
            final var rows = sorted.subList(from, Math.min(from + PAGE_SIZE, sorted.size()));
            jdbc.query(
                    MySqlQueries.LOCK,
                    ps -> ps.setString(1, packed(rows)),
                    (RowCallbackHandler) row -> locked.add(new Locked(
                            rows.get(row.getInt(1) - 1),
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
        TaskJdbc.updatePages(
                rearm, PAGE_SIZE, rows -> {
                    final var data = new StringBuilder(rows.size() * 128).append('[');
                    for (final var row : rows) {
                        appendClaim(data, row.claim());
                        data.append(",\"").append(DATETIME.format(timestamp(row.due()))).append("\"]");
                    }
                    return jdbc.update(MySqlQueries.REARM, data.append(']').toString(), timestamp(now));
                }
        );
    }

    // TaskKey enforces an ASCII alphabet without JSON metacharacters.

    @Override
    public void delete(final List<Claim> delete) {
        TaskJdbc.updatePages(delete, PAGE_SIZE, rows -> jdbc.update(MySqlQueries.DELETE, packed(rows)));
    }
}
