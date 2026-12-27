package io.github.robsonkades.chronel.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;
import io.github.robsonkades.chronel.scheduler.exception.TaskPersistenceException;
import io.github.robsonkades.chronel.scheduler.exception.UnregisteredTaskException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = HostApplication.class)
@DisplayName("Task persistence and lifecycle")
class TaskStoreTest {
    private static final Instant DUE = Instant.parse("2020-01-01T00:00:00Z");

    @Autowired
    private ChronelScheduler scheduler;
    @Autowired
    private Task.OneTime<Invoice> invoice;
    @Autowired
    private Task.Recurring daily;
    @Autowired
    private TaskRegistry registry;
    @Autowired
    private TaskStore store;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private BlockingQueue<Invoice> deliveries;

    @BeforeEach
    void reset() {
        jdbc.execute("truncate table chronel_task");
        deliveries.clear();
    }

    @DisplayName("Restricts pause and resume operations to registered tasks")
    @Test
    void controlOperationsStayWithinRegisteredDefinitions() {
        final var key = submit();
        final var foreign = new TaskKey("other-service", key.id());
        jdbc.update("update chronel_task set task_name=? where task_id=?", foreign.name(), key.id());
        assertThat(scheduler.pause(foreign)).isFalse();
        assertThat(jdbc.queryForObject("select paused from chronel_task", Boolean.class)).isFalse();
        jdbc.update("update chronel_task set paused=true");
        assertThat(scheduler.resume(foreign)).isFalse();
        assertThat(jdbc.queryForObject("select paused from chronel_task", Boolean.class)).isTrue();
    }

    @DisplayName("Generates UUIDv7 task IDs and issues a fresh UUIDv7 token per attempt")
    @Test
    void generatedIdsAndAttemptTokensAreV7() {
        final var key = scheduler.schedule(new Invoice(8), DUE);
        assertThat(UUID.fromString(key.id()).version()).isEqualTo(7);
        final var first = acquire();
        assertThat(first.key()).isEqualTo(key);
        assertThat(first.token().version()).isEqualTo(7);
        store.releaseUnstarted(first);
        final var replacement = acquire();
        assertThat(replacement.token().version()).isEqualTo(7);
        assertThat(replacement.token()).isNotEqualTo(first.token());
        assertThat(store.complete(first, true)).isFalse();
        assertThat(store.complete(replacement, true)).isTrue();
    }

    @DisplayName("Preserves the supplied invoice ID")
    @Test
    void explicitInvoiceIdIsPreserved() {
        final var key = scheduler.schedule(new Invoice(9), "invoice-2026-009", DUE);
        assertThat(key).isEqualTo(new TaskKey("invoice", "invoice-2026-009"));
        assertThat(acquire().key()).isEqualTo(key);
    }

    @DisplayName("Rolls back JDBC writes with the application transaction")
    @Test
    void jdbcWritesRollBackTogetherOnTheHostTransaction() {
        final var key = submit();
        transactions.executeWithoutResult(status -> {
            assertThat(scheduler.pause(key)).isTrue();
            assertThat(jdbc.queryForObject("select paused from chronel_task", Boolean.class)).isTrue();
            assertThat(jdbc.update(
                    "update chronel_task set priority=42 where task_name=? and task_id=?",
                    key.name(),
                    key.id()
            )).isOne();
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("select priority from chronel_task", Integer.class)).isZero();
        assertThat(acquire().key()).isEqualTo(key);
    }

    @DisplayName("Installs only the task table in the default schema")
    @Test
    void defaultSchemaInstallsOnlyTheTaskTable() {
        final var tables = jdbc.queryForList(
                "select table_name from information_schema.tables where table_schema = 'PUBLIC'",
                String.class
        );
        assertThat(tables).containsExactly("CHRONEL_TASK");
    }

    @DisplayName("Rejects ownerless claims and keeps the task available")
    @Test
    void databaseRejectsClaimsWithoutAnOwner() {
        final var key = submit();

        assertThatThrownBy(() -> jdbc.update("update chronel_task set picked = true where task_id = ?", key.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("CHRONEL_OWNERSHIP");

        assertThat(acquire().key()).isEqualTo(key);
    }

    @DisplayName("Rolls back task submission with the caller's transaction")
    @Test
    void submissionRollsBackWithTheCaller() {
        transactions.executeWithoutResult(status -> {
            final var key = submit();
            assertThat(store.exists(key)).isFalse();
            status.setRollbackOnly();
        });
        assertThat(count()).isZero();
    }

    @DisplayName("Keeps the claim valid for individual completion when H2 rejects batch completion")
    @Test
    void unsupportedBatchLeavesClaimAvailableForCompletion() {
        submit();
        final var claim = acquire();

        assertThatThrownBy(() -> store.completeBatch(List.of(claim))).isInstanceOf(TaskPersistenceException.class);

        assertThat(store.complete(claim, true)).isTrue();
        assertThat(count()).isZero();
    }

    @DisplayName("Rejects a different handler with the same name before inserting a task")
    @Test
    void rejectsUnregisteredDefinitionWithRegisteredName() {
        final var other = new Task.OneTime<>(invoice.name(), Invoice.class, deliveries::add);

        assertThatThrownBy(() -> scheduler.schedule(other, "order-42", new Invoice(42), DUE)).isInstanceOf(
                UnregisteredTaskException.class);
        assertThat(count()).isZero();
    }

    @DisplayName("Preserves the original invoice payload on a duplicate key")
    @Test
    void duplicateKeyDoesNotOverwriteTheOriginalPayload() throws Exception {
        final var key = submit();
        assertThatThrownBy(() -> scheduler.schedule(invoice, key.id(), new Invoice(8), DUE)).isInstanceOf(
                DuplicateKeyException.class);
        final var claim = acquire();
        registry.execute(claim);
        assertThat(deliveries).containsExactly(new Invoice(7));
        assertThat(store.complete(claim, true)).isTrue();
        assertThat(count()).isZero();
    }

    @DisplayName("Keeps a task available when another task with the same ID and a different name is paused")
    @Test
    void pausingOneTaskDoesNotAffectAnotherWithTheSameId() {
        store.register(daily);
        final var dailyKey = new TaskKey(daily.name(), "recurring");
        final var invoiceKey = scheduler.schedule(invoice, dailyKey.id(), new Invoice(42), DUE);

        assertThat(scheduler.pause(dailyKey)).isTrue();
        assertThat(acquire().key()).isEqualTo(invoiceKey);
    }

    @DisplayName("Allows reuse of a completed task's key and rejects its old token")
    @Test
    void completedKeyCanBeReusedWithoutAcceptingTheOldToken() {
        final var key = submit();
        final var claim = acquire();
        assertThat(store.complete(claim, true)).isTrue();

        assertThat(submit()).isEqualTo(key);
        final var replacement = acquire();
        assertThat(store.complete(claim, true)).isFalse();
        assertThat(store.complete(replacement, true)).isTrue();
    }

    @DisplayName("Allows only one of two competing transactions to claim a task")
    @Test
    void onlyOneOfTwoCompetingTransactionsCanAcquireTheRow() throws Exception {
        submit();
        final var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            final var first = executor.submit(() -> race(barrier));
            final var second = executor.submit(() -> race(barrier));
            final var results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertThat(results).filteredOn(Optional::isPresent).hasSize(1);
        }
    }

    private Optional<Claim> race(final CyclicBarrier barrier) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        return store.acquire(UUID.randomUUID());
    }

    @DisplayName("Rejects renewal and completion of an expired claim after another worker acquires the retry")
    @Test
    void anExpiredGrantCannotRenewOrFinishEvenAfterAnotherWorkerAcquiresTheRetry() {
        submit();
        final var first = acquire();
        assertThat(store.renew(first)).isTrue();
        assertThat(store.recover()).isZero();
        jdbc.update("update chronel_task set last_heartbeat = ? where claim_token = ?", DUE, first.token());
        assertThat(store.renew(first)).isFalse();
        assertThat(store.complete(first, true)).isFalse();
        assertThat(store.recover()).isOne();
        assertThat(store.recover()).isZero();
        assertThat(failures()).isOne();
        assertThat(store.acquire(UUID.randomUUID())).isEmpty();

        makeDue();
        final var second = acquire();
        assertThat(second.token()).isNotEqualTo(first.token());
        assertThat(second.payload()).isEqualTo(first.payload());
        assertThat(store.complete(first, true)).isFalse();
        assertThat(store.complete(second, true)).isTrue();
    }

    @DisplayName("Waits for an explicit resume after a one-time task exhausts its retries")
    @Test
    void exhaustedOneTimeTaskWaitsForAnExplicitResume() {
        final var key = submit();
        assertThat(store.complete(acquire(), false)).isTrue();
        makeDue();
        assertThat(store.complete(acquire(), false)).isTrue();
        assertThat(failures()).isEqualTo(2);
        assertThat(store.acquire(UUID.randomUUID())).isEmpty();
        assertThat(scheduler.resume(key)).isTrue();
        assertThat(failures()).isZero();
        assertThat(acquire().key()).isEqualTo(key);
    }

    @DisplayName("Uses priority to break ties while keeping older requests first")
    @Test
    void priorityBreaksTiesWithoutOvertakingOlderRequests() {
        final var earlier = scheduler.schedule(invoice, "early", new Invoice(1), DUE.minusSeconds(1));
        final var normal = submit();
        final var urgent = scheduler.schedule(invoice, "urgent", new Invoice(2), DUE, 10);
        assertThat(acquire().key()).isEqualTo(earlier);
        assertThat(acquire().key()).isEqualTo(urgent);
        assertThat(acquire().key()).isEqualTo(normal);
    }

    @DisplayName("Advances the recurrence and resets the retry budget after the last attempt")
    @Test
    void exhaustedRecurrenceMovesForwardAndResetsItsBudget() {
        store.register(daily);
        makeDue();
        assertThat(store.complete(acquire(), false)).isTrue();
        makeDue();
        assertThat(store.complete(acquire(), false)).isTrue();
        assertThat(failures()).isZero();
        assertThat(store.acquire(UUID.randomUUID())).isEmpty();
        makeDue();
        assertThat(acquire().key().name()).isEqualTo("daily");
    }

    @DisplayName("Preserves the claim on registration and the pause on completion")
    @Test
    void registrationPreservesTheClaimAndCompletionPreservesThePause() {
        store.register(daily);
        assertThat(store.acquire(UUID.randomUUID())).isEmpty();
        makeDue();
        final var claim = acquire();
        store.register(daily);
        assertThat(scheduler.pause(claim.key())).isTrue();
        assertThat(store.complete(claim, true)).isTrue();
        assertThat(count()).isOne();
        final var retained = jdbc.queryForObject(
                """
                        select count(*) from chronel_task where paused and not picked
                        and scheduled_time = execution_time and execution_time > last_success
                        """, Integer.class
        );
        assertThat(retained).isOne();
        makeDue();
        assertThat(store.acquire(UUID.randomUUID())).isEmpty();
        assertThat(scheduler.resume(claim.key())).isTrue();
        assertThat(acquire().key()).isEqualTo(claim.key());
    }

    @DisplayName("Keeps payloads, schedules, and pauses independent across typed task instances")
    @Test
    void typedInstancesHaveIndependentPayloadsSchedulesAndPauses() throws Exception {
        final var rate = scheduler.scheduleRecurring(new Invoice(1), Schedule.fixedRate(Duration.ofHours(1)));
        final var delay = scheduler.scheduleRecurring(
                invoice,
                new Invoice(2),
                Schedule.fixedDelay(Duration.ofHours(2))
        );
        assertThat(rate.name()).isEqualTo(invoice.name());
        assertThat(UUID.fromString(rate.id()).version()).isEqualTo(7);
        assertThat(delay).isNotEqualTo(rate);
        assertThat(store.acquire(UUID.randomUUID())).isEmpty();
        assertThat(scheduler.pause(delay)).isTrue();

        final var anchor = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("update chronel_task set scheduled_time=?, execution_time=?", anchor, anchor);
        final var first = acquire();
        assertThat(first.key()).isEqualTo(rate);
        registry.execute(first);
        assertThat(store.complete(first, true)).isTrue();
        assertThat(scheduled(rate)).isEqualTo(anchor.plusSeconds(3600));
        assertThat(store.acquire(UUID.randomUUID())).isEmpty();

        assertThat(scheduler.resume(delay)).isTrue();
        final var second = acquire();
        assertThat(second.key()).isEqualTo(delay);
        registry.execute(second);
        assertThat(scheduler.pause(delay)).isTrue();
        assertThat(store.complete(second, true)).isTrue();
        final var lastSuccess = jdbc.queryForObject(
                "select last_success from chronel_task where paused",
                Instant.class
        );
        assertThat(lastSuccess).isNotNull();
        assertThat(scheduled(delay)).isEqualTo(lastSuccess.plusSeconds(7200));
        makeDue();
        final var repeated = acquire();
        assertThat(repeated.key()).isEqualTo(rate);
        registry.execute(repeated);
        assertThat(store.complete(repeated, true)).isTrue();
        assertThat(deliveries).containsExactly(new Invoice(1), new Invoice(2), new Invoice(1));
        assertThat(count()).isEqualTo(2);
    }

    @DisplayName("Preserves the payload across retries and advances the schedule when the final attempt expires")
    @Test
    void retryAndExpiredFinalAttemptKeepThePayloadAndAdvanceTheOccurrence() {
        final var key = scheduler.scheduleRecurring(new Invoice(3), Schedule.fixedDelay(Duration.ofDays(1)));
        final var original = scheduled(key);
        makeDue();
        final var first = acquire();
        assertThat(store.complete(first, false)).isTrue();
        assertThat(scheduled(key)).isEqualTo(original);
        makeDue();
        final var retry = acquire();
        assertThat(retry.payload()).isEqualTo(first.payload());
        jdbc.update("update chronel_task set last_heartbeat=?", DUE);
        assertThat(store.recover()).isOne();
        assertThat(store.complete(retry, true)).isFalse();
        assertThat(failures()).isZero();
        final var lastFailure = jdbc.queryForObject(
                "select last_failure from chronel_task where not paused",
                Instant.class
        );
        assertThat(lastFailure).isNotNull();
        assertThat(scheduled(key)).isEqualTo(lastFailure.plusSeconds(86400));
        makeDue();
        final var next = acquire();
        assertThat(next.key()).isEqualTo(key);
        assertThat(next.payload()).isEqualTo(first.payload());
        assertThat(store.complete(next, true)).isTrue();
    }

    @DisplayName("Rejects custom recurrence code and rolls back recurring submissions with the caller")
    @Test
    void recurringSubmissionRejectsCustomCodeAndRollsBackWithItsCaller() {
        assertThatThrownBy(() -> scheduler.scheduleRecurring(new Invoice(4), (_, now) -> now.plusSeconds(1)))
                .isInstanceOf(InvalidScheduleException.class)
                .hasMessageContaining("scheduleRecurring");
        transactions.executeWithoutResult(status -> {
            scheduler.scheduleRecurring(new Invoice(4), Schedule.fixedRate(Duration.ofMinutes(5)));
            assertThat(count()).isOne();
            status.setRollbackOnly();
        });
        assertThat(count()).isZero();
    }

    private Instant scheduled(final TaskKey key) {
        return Objects.requireNonNull(jdbc.queryForObject(
                "select scheduled_time from chronel_task where task_name=? and task_id=?",
                Instant.class,
                key.name(),
                key.id()
        ));
    }

    private TaskKey submit() {
        return scheduler.schedule(invoice, "order-7", new Invoice(7), DUE);
    }

    private Claim acquire() {
        return store.acquire(UUID.randomUUID()).orElseThrow();
    }

    private void makeDue() {
        jdbc.update("update chronel_task set execution_time = ? where not picked", DUE);
    }

    private int count() {
        return Objects.requireNonNull(jdbc.queryForObject("select count(*) from chronel_task", Integer.class));
    }

    private int failures() {
        return Objects.requireNonNull(jdbc.queryForObject(
                "select consecutive_failures from chronel_task",
                Integer.class
        ));
    }
}
