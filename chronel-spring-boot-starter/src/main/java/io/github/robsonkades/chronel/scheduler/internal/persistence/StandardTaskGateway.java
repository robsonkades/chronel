package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.persistence.query.StandardSql;

/**
 * Locking JDBC fallback for H2 and drivers supporting SELECT FOR UPDATE.
 */
final class StandardTaskGateway extends JdbcTaskGateway {
    /**
     * Ordered locking read using task names or a registry lookup.
     */
    private final String select;
    /**
     * Selects the shared host clock for embedded H2.
     */
    private final boolean embeddedH2;

    /**
     * Configures standard locking reads with a direct name filter.
     *
     * @param jdbc       JDBC template for the queue data source
     * @param names      task names visible to this selection
     * @param embeddedH2 whether to use the embedded H2 clock
     */
    StandardTaskGateway(final JdbcTemplate jdbc, final Set<String> names, final boolean embeddedH2) {
        this(jdbc, names, embeddedH2, false);
    }

    /**
     * Prepares the locking read and optional membership dialect.
     *
     * @param jdbc       JDBC template for the queue data source
     * @param names      task names visible to this selection
     * @param embeddedH2 whether to use the embedded H2 clock
     * @param registry   whether to publish the selection in the registry table
     */
    StandardTaskGateway(
            final JdbcTemplate jdbc,
            final Set<String> names,
            final boolean embeddedH2,
            final boolean registry
    ) {
        super(
                jdbc,
                names,
                StandardSql.TASKS,
                registry ? (embeddedH2 ? Membership.Dialect.H2 : Membership.Dialect.MYSQL) : null
        );
        this.embeddedH2 = embeddedH2;
        select = names.isEmpty() ? "" : StandardSql.lockDue(names.size(), registry);
    }

    @Override
    public TaskGateway forNames(final Set<String> names) {
        return new StandardTaskGateway(jdbc, names, embeddedH2, membership != null);
    }

    @Override
    public Instant now() {
        // Embedded H2 freezes CURRENT_TIMESTAMP at transaction start and shares the host clock.
        return embeddedH2 ? Instant.now() : jdbc.queryForObject(
                StandardSql.CLOCK,
                (row, index) -> row.getTimestamp(1).toInstant()
        );
    }

    @Override
    List<Claim> lockDue(final Instant cutoff, final int limit) {
        return jdbc.query(
                select, ps -> {
                    ps.setMaxRows(limit);
                    ps.setTimestamp(1, Timestamp.from(cutoff));
                    bindNames(ps, 2);
                }, claimMapper
        );
    }

    @Override
    void markLockedRows(final UUID worker, final List<Claim> claims, final Instant heartbeat) {
        final var now = Timestamp.from(heartbeat);
        final var batch = TaskJdbc.batch(
                claims, (ps, claim) -> {
                    ps.setObject(1, worker);
                    ps.setObject(2, claim.token());
                    ps.setTimestamp(3, now);
                    ps.setString(4, claim.key().name());
                    ps.setString(5, claim.key().id());
                }
        );
        verifyWrites(jdbc.batchUpdate(StandardSql.MARK_CLAIM, batch), claims.size());
    }
}
