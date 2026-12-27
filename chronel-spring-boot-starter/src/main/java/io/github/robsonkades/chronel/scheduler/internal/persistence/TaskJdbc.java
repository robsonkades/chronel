package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.function.ToIntFunction;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.JdbcTransactionObjectSupport;
import org.springframework.transaction.NoTransactionException;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.github.robsonkades.chronel.scheduler.exception.TaskTransactionException;

/**
 * Protects transaction ownership and validates the update counts of paged JDBC writes.
 */
final class TaskJdbc {
    /**
     * Keeps the transaction and batch utilities stateless.
     */
    private TaskJdbc() {
    }

    // Global result caps can truncate registration, acquisition and completion batches.
    // Keep the host's template untouched and use its same transaction-bound data source.

    /**
     * Removes a host row cap that could truncate a page while retaining the data source, timeout and fetch size.
     *
     * @param template host JDBC template
     * @return the original template if uncapped, otherwise a queue-specific template
     */
    static JdbcTemplate forTaskBatches(final JdbcTemplate template) {
        if (template.getMaxRows() <= 0) {
            return template;
        }
        final var uncapped = new JdbcTemplate(Objects.requireNonNull(template.getDataSource()));
        uncapped.setQueryTimeout(template.getQueryTimeout());
        uncapped.setFetchSize(template.getFetchSize());
        return uncapped;
    }

    /**
     * Requires an active Spring transaction and a bound connection with auto-commit disabled.
     *
     * @param jdbc JDBC template for the queue data source
     * @throws TaskTransactionException if the queue connection cannot safely participate in the write
     */
    static void requireTransaction(final JdbcTemplate jdbc) {
        final var dataSource = jdbc.getDataSource();
        if (dataSource == null || !TransactionSynchronizationManager.isActualTransactionActive() || !(TransactionSynchronizationManager.getResource(
                dataSource) instanceof ConnectionHolder holder) || !matchesTransaction(
                holder)) {
            throw new TaskTransactionException("Native writes require the store's transactional DataSource");
        }
        final var autoCommit = jdbc.execute((ConnectionCallback<Boolean>) Connection::getAutoCommit);
        if (!Boolean.FALSE.equals(autoCommit)) {
            throw new TaskTransactionException("Chronel requires a transactional DataSource with auto-commit disabled");
        }
    }

    // A metadata read can bind a second connection to Spring's synchronization. For JDBC and JPA,
    // compare it with the actual transaction even when the pool disables auto-commit by default.

    /**
     * Compares connection holders when Spring exposes a JDBC transaction object.
     *
     * @param holder connection holder bound to the queue data source
     * @return whether the holders match or the transaction does not expose one for comparison
     */
    private static boolean matchesTransaction(final ConnectionHolder holder) {
        try {
            if (TransactionAspectSupport.currentTransactionStatus() instanceof DefaultTransactionStatus status && status.hasTransaction() && status.getTransaction() instanceof JdbcTransactionObjectSupport tx) {
                return tx.hasConnectionHolder() && tx.getConnectionHolder() == holder;
            }
            // Other transaction managers may not expose their JDBC connection holder.
            return true;
        } catch (final NoTransactionException programmatic) {
            // Direct gateway callers using TransactionTemplate have no @Transactional invocation.
            return true;
        }
    }

    /**
     * Partitions a write and requires every page to change exactly one row per item.
     *
     * @param <T>   input row type
     * @param items ordered input for the write
     * @param size  positive maximum rows per statement
     * @param write operation returning the number of affected rows
     * @throws org.springframework.dao.DataIntegrityViolationException if a page reports an unexpected count
     */
    static <T> void updatePages(final List<T> items, final int size, final ToIntFunction<List<T>> write) {
        for (int from = 0; from < items.size(); from += size) {
            final var rows = items.subList(from, Math.min(from + size, items.size()));
            final var count = write.applyAsInt(rows);
            if (count != rows.size()) {
                throw new DataIntegrityViolationException("Expected " + rows.size() + " task writes, got " + count);
            }
        }
    }

    /**
     * Adapts a row binder to Spring's indexed JDBC batch contract.
     *
     * @param <T>    input row type
     * @param rows   ordered rows to bind
     * @param binder parameter writer for each row
     * @return a setter that preserves input order
     */
    static <T> BatchPreparedStatementSetter batch(final List<T> rows, final Binder<T> binder) {
        return new BatchPreparedStatementSetter() {
            @Override
            public int getBatchSize() {
                return rows.size();
            }

            @Override
            public void setValues(final PreparedStatement ps, final int index) throws SQLException {
                binder.bind(ps, rows.get(index));
            }
        };
    }

    /**
     * Supplies the parameters for one element of a JDBC batch.
     *
     * @param <T> input row type
     */
    @FunctionalInterface
    interface Binder<T> {
        /**
         * Binds all parameters for a single update.
         *
         * @param statement prepared update to populate
         * @param item      row at the current batch position
         * @throws SQLException if the JDBC operation fails
         */
        void bind(final PreparedStatement statement, final T item) throws SQLException;
    }
}
