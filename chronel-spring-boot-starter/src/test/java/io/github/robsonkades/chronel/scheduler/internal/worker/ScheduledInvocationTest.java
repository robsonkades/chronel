package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import example.HostApplication.Invoice;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Execution on the application scheduler")
class ScheduledInvocationTest {
    private final LinkedBlockingQueue<Invoice> deliveries = new LinkedBlockingQueue<>();

    @DisplayName("Rechecks the lease on the application thread before invoking the handler")
    @Test
    void theHostThreadRechecksTheLeaseBeforeInvokingTheHandler() {
        final var task = new InvoiceTask(deliveries::add);
        final var caller = Thread.currentThread();
        final var checked = new CompletableFuture<Thread>();
        final var invocation = new ScheduledInvocation(
                task.registry, task.claim, NoOpChronelMetrics.INSTANCE, () -> {
            checked.complete(Thread.currentThread());
            return false;
        }
        );

        try (var pool = new SimpleAsyncTaskScheduler()) {
            assertThat(invocation.invoke(pool, Duration.ofSeconds(3))).isFalse();
            assertThat(checked).isCompleted();
            assertThat(checked.join()).isNotSameAs(caller);
            assertThat(deliveries).isEmpty();
        }
    }

    @DisplayName("Waits for the handler to return before completing an asynchronous invocation")
    @Test
    void asynchronousHandoffDoesNotFinishTheClaimBeforeTheHandlerReturns() throws Exception {
        final var release = new CountDownLatch(1);
        final var task = new InvoiceTask(invoice -> {
            deliveries.add(invoice);
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
        });

        try (var pool = new SimpleAsyncTaskScheduler(); var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            pool.setVirtualThreads(true);
            final var invocation = new ScheduledInvocation(task.registry, task.claim);
            final var result = callers.submit(() -> invocation.invoke(pool, Duration.ofSeconds(3)));
            try {
                assertThat(deliveries.poll(3, TimeUnit.SECONDS)).isEqualTo(new Invoice(42017));
                assertThat(result.isDone()).isFalse();
            } finally {
                release.countDown();
            }
            assertThat(result.get(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @DisplayName("Prevents a timed-out task from running later on the shared pool")
    @Test
    void timedOutSubmissionCannotRunLaterOnTheSharedPool() throws Exception {
        final var task = new InvoiceTask(deliveries::add);
        final var invocation = new ScheduledInvocation(task.registry, task.claim);
        final var pool = new ThreadPoolTaskScheduler();
        pool.initialize();
        final var release = new CountDownLatch(1);
        try {
            final var blocker = pool.submit(() -> release.await(10, TimeUnit.SECONDS));
            assertThat(invocation.invoke(pool, Duration.ofMillis(5))).isFalse();
            release.countDown();
            assertThat(blocker.get(2, TimeUnit.SECONDS)).isTrue();
            pool.submit(invocation).get(2, TimeUnit.SECONDS);
            assertThat(deliveries).isEmpty();
        } finally {
            release.countDown();
            pool.destroy();
        }
    }

    @DisplayName("Skips the handler when the calling thread is interrupted")
    @Test
    void interruptedCallerDoesNotStartTheHandler() throws Exception {
        final var task = new InvoiceTask(deliveries::add);
        final var invocation = new ScheduledInvocation(task.registry, task.claim);

        try (var pool = new SimpleAsyncTaskScheduler(); var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            final var result = callers.submit(() -> {
                Thread.currentThread().interrupt();
                return invocation.invoke(pool, Duration.ofSeconds(1));
            });
            assertThat(result.get(2, TimeUnit.SECONDS)).isFalse();
            assertThat(deliveries).isEmpty();
        }
    }
}
