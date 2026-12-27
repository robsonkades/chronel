package io.github.robsonkades.chronel.scheduler;

import java.time.Instant;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import example.HostApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HostApplication.class, properties = "spring.autoconfigure.exclude=")
@DisplayName("JPA transaction integration")
class JpaHostTransactionTest {
    @PersistenceContext
    private EntityManager em;

    @DisplayName("Rolls back application changes and scheduled work in the same transaction")
    @Test
    void hostAndSchedulerUseTheSameTransaction(
            @Autowired final TransactionTemplate transactions,
            @Autowired final JdbcTemplate jdbc,
            @Autowired final ChronelScheduler scheduler
    ) {
        assertThat(transactions.getTransactionManager()).isInstanceOf(JpaTransactionManager.class);
        transactions.executeWithoutResult(status -> {
            final var key = scheduler.schedule(new HostApplication.Invoice(7), "rollback", Instant.EPOCH);
            assertThat(em
                    .createNativeQuery("update chronel_task set priority=42 where task_id='rollback'")
                    .executeUpdate()).isOne();
            assertThat(scheduler.pause(key)).isTrue();
            assertThat(jdbc.queryForObject("select priority from chronel_task where paused", Integer.class)).isEqualTo(
                    42);
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForList("select task_id from chronel_task")).isEmpty();
    }
}
