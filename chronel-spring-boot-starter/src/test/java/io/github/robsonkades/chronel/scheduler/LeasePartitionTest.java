package io.github.robsonkades.chronel.scheduler;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import example.HostApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;
import io.github.robsonkades.chronel.scheduler.internal.worker.PollSignal;
import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@SpringBootTest(classes = {HostApplication.class, LeasePartitionTest.Destination.class}, properties = {
        "chronel.worker-enabled=false", "chronel.workers=1", "chronel.heartbeat-interval=100ms",
        "chronel.lease-duration=500ms", "chronel.poll-interval=20ms", "chronel.retry-delay=10ms"
})
class LeasePartitionTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class Destination {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Set<Integer> accepted = ConcurrentHashMap.newKeySet();
        final AtomicInteger calls = new AtomicInteger();

        @Bean
        Task.OneTime<Integer> transfer() {
            return new Task.OneTime<>("transfer", Integer.class, id -> {
                if (calls.incrementAndGet() == 1) {
                    started.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (final InterruptedException ignoredByDestination) {
                        interrupted.countDown();
                        release.await(10, TimeUnit.SECONDS);
                    }
                }
                // The destination, not the worker's interrupt, enforces idempotency.
                accepted.add(id);
            });
        }
    }

    @Test
    void aDisconnectedWorkerCannotConfirmAfterRecoveryByAnotherWorker(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final TaskRegistry registry,
            @Autowired final ChronelProperties properties,
            @Autowired final TaskStore store,
            @Autowired final Destination destination
    ) throws Exception {
        final var partition = mock(TaskStore.class, delegatesTo(store));
        doReturn(0).when(partition).recover();
        doAnswer(call -> {
            if (destination.started.getCount() == 0) {
                throw new IllegalStateException("Disconnected");
            }
            return store.renew(call.getArgument(0));
        }).when(partition).renew(any());
        final var beans = new DefaultListableBeanFactory();
        final var a = new TaskWorker(
                partition, registry, properties, new PollSignal(), beans, NoOpChronelMetrics.INSTANCE
        );
        final var b = new TaskWorker(store, registry, properties, new PollSignal(), beans, NoOpChronelMetrics.INSTANCE);
        final var key = scheduler.enqueue(42);
        try {
            a.start();
            assertThat(destination.started.await(3, TimeUnit.SECONDS)).isTrue();
            b.start();
            assertThat(destination.interrupted.await(3, TimeUnit.SECONDS)).isTrue();
            await().atMost(5, TimeUnit.SECONDS).until(() -> !store.exists(key));
            assertThat(destination.calls.get()).isEqualTo(2);
        } finally {
            destination.release.countDown();
            a.stop();
            b.stop();
        }
        assertThat(destination.accepted).containsExactly(42);
        verify(partition, never()).complete(any(), anyBoolean());
    }
}
