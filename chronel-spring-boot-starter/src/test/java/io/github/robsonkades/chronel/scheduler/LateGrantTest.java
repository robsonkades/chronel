package io.github.robsonkades.chronel.scheduler;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import example.HostApplication;
import example.HostApplication.Invoice;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;

import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;
import io.github.robsonkades.chronel.scheduler.internal.worker.PollSignal;
import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@SpringBootTest(classes = HostApplication.class, properties = {"chronel.worker-enabled=false", "chronel.workers=1", "chronel.max-attempts=2", "chronel.retry-delay=1ms", "chronel.heartbeat-interval=100ms", "chronel.lease-duration=400ms", "chronel.poll-interval=10ms"})
@DisplayName("Delayed acquisition responses")
class LateGrantTest {
    @DisplayName("Prevents duplicate execution after another worker recovers and completes the task")
    @Test
    void aRecoveredAndCompletedGrantCannotStartAgain(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final TaskStore store,
            @Autowired final TaskRegistry registry,
            @Autowired final ChronelProperties properties,
            @Autowired final BlockingQueue<Invoice> deliveries
    ) throws Exception {
        final var acquired = new CountDownLatch(1);
        final var resume = new CountDownLatch(1);
        final var nextPoll = new CountDownLatch(1);
        // Delay only the return from the first real, committed acquisition.
        final var delayed = mock(TaskStore.class, delegatesTo(store));
        doAnswer(call -> {
            final UUID workerId = call.getArgument(0);
            final int limit = call.getArgument(1);
            final var claims = store.acquire(workerId, limit);
            if (acquired.getCount() == 0) {
                nextPoll.countDown();
            } else {
                acquired.countDown();
                assertThat(resume.await(10, TimeUnit.SECONDS)).isTrue();
            }
            return claims;
        }).when(delayed).acquire(any(), anyInt());

        final var worker = new TaskWorker(
                delayed,
                registry,
                properties,
                new PollSignal(),
                new DefaultListableBeanFactory(),
                NoOpChronelMetrics.INSTANCE
        );
        final var invoice = new Invoice(42);
        final var key = scheduler.enqueue(invoice);
        worker.start();
        try {
            assertThat(acquired.await(3, TimeUnit.SECONDS)).isTrue();
            final var replacement = await()
                    .atMost(Duration.ofSeconds(5))
                    .until(() -> store.acquire(UUID.randomUUID()), java.util.Optional::isPresent)
                    .orElseThrow();
            registry.execute(replacement);
            assertThat(store.complete(replacement, true)).isTrue();
            assertThat(store.exists(key)).isFalse();
            resume.countDown();
            assertThat(nextPoll.await(3, TimeUnit.SECONDS)).isTrue();
        } finally {
            resume.countDown();
            worker.stop();
        }
        assertThat(deliveries).containsExactly(invoice);
    }
}
