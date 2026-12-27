package io.github.robsonkades.chronel.scheduler;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import example.HostApplication;
import example.HostApplication.Invoice;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = HostApplication.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:chronel-quality-store", "chronel.worker-enabled=false",
        "chronel.workers=3", "chronel.recovery-batch-size=4", "chronel.batch-size=2",
        "chronel.max-attempts=2", "chronel.retry-delay=1h", "chronel.retry-jitter=5s"
})
@DisplayName("Queue recovery and concurrent updates")
class TaskStoreQualityTest {
    @Autowired
    private ChronelScheduler scheduler;
    @Autowired
    private Task.OneTime<Invoice> invoice;
    @Autowired
    private TaskStore store;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clearTasks() {
        jdbc.execute("truncate table chronel_task");
    }

    @DisplayName("Rolls back invalid recurring completions and pauses the task only after recovery exhausts retries")
    @Test
    void invalidRecurrenceRollsBackNormalCompletionAndIsPausedOnlyOnExhaustedRecovery() {
        submit("invalid");
        final var claim = acquire();
        jdbc.update("update chronel_task set recurrence='invalid', consecutive_failures=1");

        assertThatThrownBy(() -> store.complete(claim, true)).isInstanceOf(InvalidScheduleException.class);
        assertThatThrownBy(() -> store.complete(claim, false)).isInstanceOf(InvalidScheduleException.class);
        assertThat(store.renew(claim)).isTrue();
        jdbc.update("update chronel_task set last_heartbeat=?", Instant.EPOCH);
        assertThat(store.recover()).isOne();
        assertThat(jdbc.queryForObject(
                """
                        select count(*) from chronel_task
                        where paused and not picked and consecutive_failures=2 and claim_token is null
                        """, Integer.class
        )).isOne();
    }

    @DisplayName("Pauses an oversized stored recurrence when retries run out")
    @Test
    void oversizedStoredRecurrenceIsPausedOnExhaustion() {
        scheduler.schedule(invoice, "oversized", new Invoice(42), Instant.EPOCH);
        assertThat(store.acquire(UUID.randomUUID(), 1)).hasSize(1);
        jdbc.update(
                "update chronel_task set last_heartbeat=?, recurrence=?, consecutive_failures=1",
                Instant.EPOCH,
                "delay PT1S" + " ".repeat(4600)
        );
        assertThat(store.recover()).isOne();
        assertThat(jdbc.queryForObject(
                "select count(*) from chronel_task where paused and not picked and claim_token is null",
                Integer.class
        )).isOne();
    }

    @DisplayName("Isolates an invalid recurrence and recovers the other expired claims in the batch")
    @Test
    void anInvalidRecurrenceIsPausedWithoutRollingBackTheRestOfTheExpiryPage() {
        for (final var id : java.util.List.of("a", "b", "c")) {
            scheduler.schedule(invoice, id, new Invoice(42), Instant.EPOCH);
        }
        assertThat(store.acquire(UUID.randomUUID(), 2)).hasSize(2);
        assertThat(store.acquire(UUID.randomUUID(), 1)).hasSize(1);
        jdbc.update("update chronel_task set last_heartbeat=?", Instant.EPOCH);
        jdbc.update("update chronel_task set recurrence='invalid', consecutive_failures=1 where task_id='b'");

        assertThat(store.recover()).isEqualTo(3);
        assertThat(jdbc.queryForObject(
                """
                        select count(*) from chronel_task where not picked and not paused and consecutive_failures=1
                        and last_failure is not null and task_id in ('a','c')
                        """, Integer.class
        )).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                """
                        select count(*) from chronel_task where task_id='b' and paused and consecutive_failures=2
                        and not picked and claim_token is null and last_heartbeat is null and last_failure is not null
                        """, Integer.class
        )).isOne();
        assertThat(store.recover()).isZero();
    }

    @DisplayName("Rolls back recovery when the database fails to pause an invalid schedule")
    @Test
    void databaseFailureWhilePausingAnInvalidScheduleRollsBackRecovery() {
        scheduler.schedule(invoice, "a", new Invoice(42), Instant.EPOCH);
        scheduler.schedule(invoice, "b", new Invoice(43), Instant.EPOCH);
        assertThat(store.acquire(UUID.randomUUID(), 2)).hasSize(2);
        jdbc.update("update chronel_task set last_heartbeat=?", Instant.EPOCH);
        jdbc.update("update chronel_task set recurrence='invalid', consecutive_failures=1 where task_id='b'");
        jdbc.execute("alter table chronel_task add constraint reject_pause check (not paused)");
        try {
            assertThatThrownBy(store::recover).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where picked",
                    Integer.class
            )).isEqualTo(2);
        } finally {
            jdbc.execute("alter table chronel_task drop constraint reject_pause");
        }
        assertThat(store.recover()).isEqualTo(2);
    }

    @Test
    void retryJitterOnlyAddsToTheConfiguredDelay() {
        submit("jitter");
        assertThat(store.complete(acquire(), false)).isTrue();
        assertThat(jdbc.queryForObject("""
                select datediff('millisecond', last_failure, execution_time) from chronel_task
                """, Long.class)).isBetween(3_600_000L, 3_605_000L);
    }

    @Test
    void recoveryCommitsEachPageIndependentlyOfTheWorkerCount() {
        for (int i = 0; i < 6; i++) {
            scheduler.schedule(invoice, "page-" + i, new Invoice(i), Instant.EPOCH);
        }
        for (int i = 0; i < 3; i++) {
            assertThat(store.acquire(UUID.randomUUID(), 2)).hasSize(2);
        }
        jdbc.update("update chronel_task set last_heartbeat=?", Instant.EPOCH);
        assertThat(store.recover()).isEqualTo(4);
        assertThat(jdbc.queryForObject("select count(*) from chronel_task where picked", Integer.class)).isEqualTo(2);
        assertThat(store.recover()).isEqualTo(2);
        assertThat(store.recover()).isZero();
        assertThat(jdbc.queryForList("select consecutive_failures from chronel_task", Integer.class))
                .hasSize(6).containsOnly(1);
    }

    @DisplayName("Restores the original task and discards the new one on rollback")
    @Test
    void rollingBackChangesRestoresTheOriginalTaskAndDiscardsTheNewOne() {
        final var original = submit("original");
        transactions.executeWithoutResult(status -> {
            assertThat(scheduler.pause(original)).isTrue();
            final var second = submit("second");
            assertThat(jdbc.queryForObject("select count(*) from chronel_task", Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("select task_id from chronel_task where paused", String.class)).isEqualTo(
                    original.id());
            assertThat(store.exists(second)).isFalse();
            status.setRollbackOnly();
        });

        assertThat(jdbc.queryForList("select task_id from chronel_task", String.class)).containsExactly(original.id());
        assertThat(acquire().key()).isEqualTo(original);
    }

    @DisplayName("Acquires only eligible tasks within the available capacity and batch limit")
    @Test
    void aBatchRespectsFreeSlotsAndConfiguredLimitAndSkipsIneligibleRows() {
        final var worker = UUID.randomUUID();
        final var paused = submit("a-paused");
        assertThat(scheduler.pause(paused)).isTrue();
        final var first = submit("b");
        final var second = submit("c");
        final var third = submit("d");
        final var fourth = submit("e");
        final var tomorrow = Instant.now().plusSeconds(86_400);
        scheduler.schedule(invoice, "future", new Invoice(99), tomorrow);

        assertThat(store.acquire(worker, 0)).isEmpty();
        final var batch = store.acquire(worker, 3);
        assertThat(batch).extracting(Claim::key).containsExactlyInAnyOrder(first, second);
        assertThat(batch).extracting(Claim::token).doesNotContainNull().doesNotHaveDuplicates();
        assertThat(store.acquire(worker, 1)).extracting(Claim::key).containsExactly(third);
        final var peer = UUID.randomUUID();
        assertThat(store.acquire(peer, 2)).extracting(Claim::key).containsExactly(fourth);
        assertThat(store.acquire(peer, 1)).isEmpty();
    }

    @DisplayName("Preserves the pause and protects the replacement when releasing an unstarted claim")
    @Test
    void releasingAnUnstartedClaimPreservesPauseAndCannotReleaseItsReplacement() {
        final var key = submit("unstarted");
        final var first = acquire();
        assertThat(scheduler.pause(key)).isTrue();
        store.releaseUnstarted(first);
        final var retained = jdbc.queryForObject(
                """
                        select count(*) from chronel_task
                        where paused and not picked and consecutive_failures = 0
                        and last_failure is null and last_success is null
                        """, Integer.class
        );
        assertThat(retained).isOne();
        assertThat(store.acquire(UUID.randomUUID())).isEmpty();

        assertThat(scheduler.resume(key)).isTrue();
        final var replacement = acquire();
        assertThat(replacement.token()).isNotEqualTo(first.token());
        store.releaseUnstarted(first);
        assertThat(store.renew(replacement)).isTrue();
        assertThat(store.complete(replacement, true)).isTrue();
    }

    @DisplayName("Counts concurrent reports of the same failure as a single attempt")
    @Test
    void racingFailureReportsChargeOnlyOneAttempt() throws Exception {
        submit("race");
        final var claim = acquire();
        final var start = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            final var first = pool.submit(() -> reportFailure(start, claim));
            final var second = pool.submit(() -> reportFailure(start, claim));
            final boolean firstWon = first.get(10, TimeUnit.SECONDS);
            final boolean secondWon = second.get(10, TimeUnit.SECONDS);
            assertThat(firstWon).isNotEqualTo(secondWon);
        }

        final var retryRows = jdbc.queryForObject(
                """
                        select count(*) from chronel_task
                        where consecutive_failures = 1 and last_failure is not null
                        and not picked and not paused and execution_time > last_failure
                        """, Integer.class
        );
        assertThat(retryRows).isOne();
        assertThat(store.renew(claim)).isFalse();
        assertThat(store.acquire(UUID.randomUUID())).isEmpty();
    }

    @DisplayName("Preserves the pause on renewal and rejects stale tokens after key reuse")
    @Test
    void aHeartbeatPreservesPauseAndAnObsoleteGrantCannotRenewAReusedKey() {
        final var key = submit("reused");
        final var original = acquire();
        assertThat(scheduler.pause(key)).isTrue();
        assertThat(store.renew(original)).isTrue();
        assertThat(jdbc.queryForObject("select paused from chronel_task", Boolean.class)).isTrue();
        assertThat(store.complete(original, true)).isTrue();

        assertThat(submit("reused")).isEqualTo(key);
        final var replacement = acquire();
        assertThat(replacement.token()).isNotEqualTo(original.token());
        assertThat(store.renew(original)).isFalse();
        assertThat(store.complete(original, false)).isFalse();
        assertThat(store.renew(replacement)).isTrue();
        assertThat(store.complete(replacement, true)).isTrue();
    }

    private boolean reportFailure(final CyclicBarrier start, final Claim claim) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        return store.complete(claim, false);
    }

    private TaskKey submit(final String id) {
        return scheduler.schedule(invoice, id, new Invoice(7), Instant.EPOCH);
    }

    private Claim acquire() {
        return store.acquire(UUID.randomUUID()).orElseThrow();
    }
}
