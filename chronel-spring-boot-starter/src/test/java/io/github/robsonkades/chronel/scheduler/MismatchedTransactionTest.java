package io.github.robsonkades.chronel.scheduler;

import java.time.Instant;

import example.HostApplication;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.robsonkades.chronel.scheduler.exception.TaskTransactionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = {HostApplication.class, MismatchedTransactionTest.OtherDatabase.class})
@DisplayName("Transactions across separate data sources")
class MismatchedTransactionTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class OtherDatabase {
        @Bean
        DataSourceTransactionManager transactionManager() {
            return new DataSourceTransactionManager(new DriverManagerDataSource("jdbc:h2:mem:business"));
        }
    }

    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private ChronelScheduler scheduler;
    @Autowired
    private JdbcTemplate jdbc;

    @DisplayName("Prevents a synchronized connection from committing outside the caller's transaction")
    @Test
    void aSynchronizedConnectionCannotCommitWorkOutsideTheCallersTransaction() {
        transactions.executeWithoutResult(status -> {
            // A read can bind a connection even when another database owns the transaction.
            jdbc.queryForObject("SELECT 1", Integer.class);
            assertThatThrownBy(() -> scheduler.schedule(new HostApplication.Invoice(1), "wrong-db", Instant.EPOCH))
                    .isInstanceOf(TaskTransactionException.class)
                    .hasMessageContaining("transactional DataSource");
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForList("SELECT task_id FROM chronel_task")).isEmpty();
    }

    @DisplayName("Disabling auto-commit leaves the second connection outside the transaction")
    @Test
    void disablingAutoCommitDoesNotEnlistTheOtherConnection() {
        transactions.executeWithoutResult(status -> {
            jdbc.execute((ConnectionCallback<@Nullable Void>) connection -> {
                connection.setAutoCommit(false);
                return null;
            });
            assertThatThrownBy(() -> scheduler.enqueue(new HostApplication.Invoice(2)))
                    .isInstanceOf(TaskTransactionException.class)
                    .hasMessageContaining("transactional DataSource");
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForList("SELECT task_id FROM chronel_task")).isEmpty();
    }
}
