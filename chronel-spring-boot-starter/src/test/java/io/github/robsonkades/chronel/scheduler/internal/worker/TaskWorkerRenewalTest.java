package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import example.HostApplication.Invoice;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import io.github.robsonkades.chronel.scheduler.ChronelProperties;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Claim renewal during execution")
class TaskWorkerRenewalTest {
    private final TaskStore store = mock(TaskStore.class);
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    private final LinkedBlockingQueue<Invoice> deliveries = new LinkedBlockingQueue<>();
    private final InvoiceTask task = new InvoiceTask(deliveries::add);
    private final Claim claim = task.claim;

    private TaskWorker worker() {
        return worker(task, Duration.ofMillis(20));
    }

    private TaskWorker worker(final InvoiceTask invoice, final Duration heartbeatInterval) {
        return worker(invoice, heartbeatInterval, Duration.ofSeconds(10));
    }

    private TaskWorker worker(final InvoiceTask invoice, final Duration heartbeatInterval, final Duration lease) {
        when(store.acquire(any(), anyInt())).thenReturn(List.of(invoice.claim)).thenReturn(List.of());
        final var properties = new ChronelProperties(
                Duration.ofSeconds(1),
                heartbeatInterval,
                lease,
                Duration.ofSeconds(1),
                1,
                1,
                1,
                ChronelProperties.Acquisition.AUTO
        );
        return new TaskWorker(
                store,
                invoice.registry,
                properties,
                new PollSignal(),
                beans,
                NoOpChronelMetrics.INSTANCE
        );
    }

    @DisplayName("Keeps invoice data, tokens, and private error details out of diagnostics")
    @ParameterizedTest(name = "use application scheduler = {0}")
    @ValueSource(booleans = {false, true})
    @ExtendWith(OutputCaptureExtension.class)
    void handlerDiagnosticsExcludeSensitiveData(
            final boolean useHostPool,
            final CapturedOutput output
    ) throws Exception {
        final var name = new CompletableFuture<String>();
        final var failing = new InvoiceTask(_ -> {
            name.complete(Thread.currentThread().getName());
            throw new IllegalArgumentException("private-message", new Exception("private-cause"));
        });
        final var attempt = failing.claim;
        final var worker = worker(failing, Duration.ofSeconds(3));
        when(store.renew(attempt)).thenReturn(true);
        when(store.complete(attempt, false)).thenReturn(true);

        final var host = new ThreadPoolTaskScheduler();
        if (useHostPool) {
            host.setThreadNamePrefix("host-");
            host.initialize();
            beans.registerSingleton("taskScheduler", host);
        }
        try {
            worker.start();
            assertThat(name.get(3, TimeUnit.SECONDS))
                    .startsWith(useHostPool ? "host-" : "chronel-task-")
                    .doesNotContain(attempt.token().toString());
        } finally {
            worker.stop();
            host.shutdown();
        }
        verify(store).complete(attempt, false);
        assertThat(output.getAll())
                .contains("Handler failed for invoice (java.lang.IllegalArgumentException)")
                .doesNotContain(
                        attempt.key().id(),
                        attempt.token().toString(),
                        attempt.payload(),
                        "Invoice[number=42017]",
                        "private-message",
                        "private-cause"
                );
    }

    @DisplayName("Allows a handler to stop its own worker and still commit the result")
    @Test
    void handlerCanStopItsOwnWorkerAndStillCommit() throws Exception {
        final var running = new CompletableFuture<TaskWorker>();
        final var returned = new CountDownLatch(1);
        final var stopping = new InvoiceTask(_ -> {
            running.join().stop();
            returned.countDown();
        });
        final var worker = worker(stopping, Duration.ofMillis(20));
        running.complete(worker);
        when(store.renew(stopping.claim)).thenReturn(true);
        when(store.complete(stopping.claim, true)).thenReturn(true);

        worker.start();
        try {
            assertThat(returned.await(3, TimeUnit.SECONDS)).isTrue();
        } finally {
            worker.stop();
        }
        assertThat(worker.isRunning()).isFalse();
        verify(store).complete(stopping.claim, true);
    }

    @DisplayName("Skips the handler without consuming a retry when ownership verification fails")
    @Test
    void failedOwnershipCheckSkipsTheHandlerWithoutChargingARetry() throws Exception {
        final var heartbeat = Duration.ofMillis(20);
        final var worker = worker(task, heartbeat);
        when(store.renew(claim)).thenThrow(new IllegalStateException("database unavailable"));
        when(store.acquire(any(), anyInt())).thenAnswer(_ -> {
            // Cross the initial validation threshold even if the periodic heartbeat has not run.
            Thread.sleep(heartbeat);
            return List.of(claim);
        }).thenReturn(List.of());

        worker.start();
        try {
            await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> verify(store).releaseUnstarted(claim));
        } finally {
            worker.stop();
        }
        assertThat(deliveries).isEmpty();
        verify(store, never()).complete(claim, false);
    }

    @DisplayName("Returns a claim acquired while shutdown is in progress")
    @Test
    void shutdownReturnsAnAcquisitionThatWasStillInFlight() throws Exception {
        final var worker = worker();
        final var acquiring = new CountDownLatch(1);
        final var acquired = new CountDownLatch(1);
        when(store.acquire(any(), anyInt())).thenAnswer(_ -> {
            acquiring.countDown();
            acquired.await(5, TimeUnit.SECONDS);
            return List.of(claim);
        });
        worker.start();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(acquiring.await(3, TimeUnit.SECONDS)).isTrue();
            final var stopped = executor.submit(() -> {
                Thread.currentThread().interrupt();
                worker.stop();
                return Thread.currentThread().isInterrupted();
            });
            try {
                await().atMost(Duration.ofSeconds(3)).until(() -> !worker.isRunning());
                assertThat(stopped.isDone()).isFalse();
            } finally {
                acquired.countDown();
            }
            assertThat(stopped.get(3, TimeUnit.SECONDS)).isTrue();
            verify(store).releaseUnstarted(claim);
            assertThat(deliveries).isEmpty();
        } finally {
            acquired.countDown();
            worker.stop();
        }
    }

    @DisplayName("Renews the lease during shutdown until the completion transaction commits")
    @Test
    void shutdownWaitsForTheCompletionTransactionAndKeepsRenewing() throws Exception {
        final var worker = worker();
        final var committing = new CountDownLatch(1);
        final var committed = new CountDownLatch(1);
        final var draining = new CountDownLatch(1);
        final var renewed = new CountDownLatch(2);
        when(store.renew(claim)).thenAnswer(_ -> {
            if (draining.getCount() == 0) {
                renewed.countDown();
            }
            return true;
        });
        when(store.complete(claim, true)).thenAnswer(_ -> {
            committing.countDown();
            return committed.await(8, TimeUnit.SECONDS);
        });
        worker.start();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(committing.await(3, TimeUnit.SECONDS)).isTrue();
            final var stopped = executor.submit(() -> worker.stop());
            try {
                await().atMost(Duration.ofSeconds(3)).until(() -> !worker.isRunning());
                draining.countDown();
                assertThat(renewed.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(stopped.isDone()).isFalse();
            } finally {
                committed.countDown();
            }
            stopped.get(3, TimeUnit.SECONDS);
        } finally {
            committed.countDown();
            worker.stop();
        }
    }

    @DisplayName("Interrupts a running handler when the worker loses its claim")
    @Test
    void losingOwnershipStillInterruptsARunningHandler() throws Exception {
        final var running = new CountDownLatch(1);
        final var interrupted = new CompletableFuture<Boolean>();
        final var release = new CountDownLatch(1);
        final var blocked = new InvoiceTask(_ -> {
            running.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
                interrupted.complete(false);
            } catch (final InterruptedException expected) {
                interrupted.complete(true);
            }
        });
        when(store.renew(blocked.claim)).thenAnswer(_ -> running.getCount() > 0);
        final var worker = worker(blocked, Duration.ofMillis(20));
        worker.start();
        try {
            assertThat(interrupted.get(3, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
            worker.stop();
        }
    }

    @DisplayName("Allows commit cleanup to finish when renewal encounters a released token")
    @Test
    void aRenewalThatSeesTheReleasedTokenMustNotInterruptCommitCleanup() throws Exception {
        final var committed = new CountDownLatch(1);
        final var renewals = new CountDownLatch(2);
        final var cleaned = new CompletableFuture<Boolean>();
        when(store.renew(claim)).thenAnswer(_ -> {
            if (committed.getCount() > 0) {
                return true;
            }
            renewals.countDown();
            return false;
        });
        when(store.complete(claim, true)).thenAnswer(_ -> {
            committed.countDown();
            try {
                // A second renewal cannot start until the first one has fully returned.
                cleaned.complete(renewals.await(5, TimeUnit.SECONDS));
            } catch (final InterruptedException interrupted) {
                cleaned.complete(false);
            }
            return true;
        });
        final var worker = worker();
        worker.start();
        try {
            assertThat(cleaned.get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            worker.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aStalledOrFailingRenewalCannotExtendTheLease(final boolean stalled) throws Exception {
        final var started = new CountDownLatch(1);
        final var interrupted = new CountDownLatch(1);
        final var exit = new CountDownLatch(1);
        final var blocked = new InvoiceTask(_ -> {
            started.countDown();
            try {
                exit.await(5, TimeUnit.SECONDS);
            } catch (final InterruptedException expected) {
                interrupted.countDown();
                exit.await(5, TimeUnit.SECONDS);
            }
        });
        final var worker = worker(blocked, Duration.ofMillis(100), Duration.ofMillis(450));
        when(store.renew(blocked.claim)).thenAnswer(_ -> {
            if (started.getCount() != 0) {
                return true;
            }
            if (stalled) {
                return exit.await(5, TimeUnit.SECONDS);
            }
            throw new IllegalStateException("offline");
        });
        worker.start();
        try {
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
            verify(store).acquire(any(), anyInt());
        } finally {
            exit.countDown();
            worker.stop();
        }
        verify(store, never()).complete(blocked.claim, true);
        verify(store, never()).complete(blocked.claim, false);
    }
}
