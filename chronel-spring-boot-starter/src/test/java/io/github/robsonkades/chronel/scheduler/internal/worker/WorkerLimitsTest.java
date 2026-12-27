package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import tools.jackson.databind.ObjectMapper;

import io.github.robsonkades.chronel.scheduler.ChronelProperties;
import io.github.robsonkades.chronel.scheduler.Task;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkerLimitsTest {
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    private final MockEnvironment environment = new MockEnvironment();
    private final TaskStore store = mock(TaskStore.class);
    private final Claim first = new Claim(new TaskKey("mail", "a"), UUID.randomUUID(), "100");
    private final Claim second = new Claim(new TaskKey("mail", "b"), UUID.randomUUID(), "101");

    private TaskRegistry registry(final Task.Handler<Integer> handler) {
        beans.registerSingleton("mail", new Task.OneTime<>("mail", Integer.class, handler));
        final var registry = new TaskRegistry(beans, environment, new ObjectMapper());
        registry.afterSingletonsInstantiated();
        return registry;
    }

    private TaskWorker worker(final TaskRegistry registry, final int slots) {
        final var properties = new ChronelProperties(
                Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ofSeconds(4), Duration.ofSeconds(1),
                2, slots, slots, ChronelProperties.Acquisition.AUTO
        );
        return new TaskWorker(store, registry, properties, new PollSignal(), beans, NoOpChronelMetrics.INSTANCE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aTimeoutKeepsTheSlotAndLeaseUntilTheHandlerExits(final boolean external) throws Exception {
        environment.setProperty("chronel.execution-timeouts[mail]", "150ms");
        final var cancelled = new CountDownLatch(1);
        final var renewed = new CountDownLatch(2);
        final var exit = new CountDownLatch(1);
        final var registry = registry(_ -> {
            try {
                exit.await(5, TimeUnit.SECONDS);
            } catch (final InterruptedException expected) {
                cancelled.countDown();
                exit.await(5, TimeUnit.SECONDS);
            }
        });
        when(store.acquire(any(), anyInt())).thenReturn(List.of(first)).thenReturn(List.of());
        when(store.renew(first)).thenAnswer(_ -> {
            if (cancelled.getCount() == 0) {
                renewed.countDown();
            }
            return true;
        });
        when(store.complete(first, false)).thenReturn(true);
        final var host = new ThreadPoolTaskScheduler();
        if (external) {
            host.initialize();
            beans.registerSingleton("taskScheduler", host);
        }
        final var worker = worker(registry, 1);
        try {
            worker.start();
            assertThat(cancelled.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(renewed.await(2, TimeUnit.SECONDS)).isTrue();
            verify(store).acquire(any(), anyInt());
            verify(store, never()).complete(first, false);
        } finally {
            exit.countDown();
            worker.stop();
            host.shutdown();
        }
        verify(store).complete(first, false);
        verify(store, never()).complete(first, true);
    }

    @Test
    void aLocalWakeCannotBypassThePollFailureDelay() throws Exception {
        final var failed = new CountDownLatch(1);
        final var nextPoll = new CountDownLatch(1);
        final var signal = new PollSignal();
        final var registry = registry(_ -> {});
        final var properties = new ChronelProperties(
                Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(4), Duration.ofSeconds(1),
                2, 1, 1, ChronelProperties.Acquisition.AUTO
        );
        when(store.acquire(any(), anyInt())).thenAnswer(_ -> {
            signal.wake();
            failed.countDown();
            throw new IllegalStateException("offline");
        }).thenAnswer(_ -> {
            nextPoll.countDown();
            return List.of();
        });
        final var worker = new TaskWorker(store, registry, properties, signal, beans, NoOpChronelMetrics.INSTANCE);
        try {
            worker.start();
            assertThat(failed.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(nextPoll.await(200, TimeUnit.MILLISECONDS)).isFalse();
            assertThat(nextPoll.await(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            worker.stop();
        }
    }

    @Test
    void twoWorkersShareOneRenewalPermitAndBothMakeProgress() throws Exception {
        environment.setProperty("chronel.renewal-concurrency", "1");
        final var running = new CountDownLatch(2);
        final var unblock = new CountDownLatch(1);
        final var finish = new CountDownLatch(1);
        final var active = new AtomicInteger();
        final var peak = new AtomicInteger();
        final var registry = registry(_ -> {
            running.countDown();
            finish.await(8, TimeUnit.SECONDS);
        });
        when(store.acquire(any(), anyInt()))
                .thenReturn(List.of(first)).thenReturn(List.of(second)).thenReturn(List.of());
        when(store.renew(any())).thenAnswer(_ -> {
            if (running.getCount() == 0) {
                peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                try {
                    return unblock.await(5, TimeUnit.SECONDS);
                } finally {
                    active.decrementAndGet();
                }
            }
            return true;
        });
        when(store.complete(any(), eq(true))).thenReturn(true);
        final var a = worker(registry, 1);
        final var b = worker(registry, 1);
        try {
            a.start();
            b.start();
            assertThat(running.await(2, TimeUnit.SECONDS)).isTrue();
            await().atMost(Duration.ofSeconds(2)).until(() -> registry.limits().renewals().hasQueuedThreads());
            assertThat(peak.get()).isOne();
            unblock.countDown();
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                verify(store, atLeastOnce()).renew(first);
                verify(store, atLeastOnce()).renew(second);
            });
        } finally {
            unblock.countDown();
            finish.countDown();
            a.stop();
            b.stop();
        }
        assertThat(registry.limits().renewals().availablePermits()).isOne();
        assertThat(peak.get()).isOne();
    }

    @Test
    void thePayloadBudgetLimitsJdbcPagesAndChargesActualCharactersUntilCommit() throws Exception {
        environment.setProperty("chronel.payload.max-chars", "5");
        environment.setProperty("chronel.payload.max-in-flight-chars", "8");
        final var delivered = new CountDownLatch(2);
        final var exit = new CountDownLatch(1);
        final var registry = registry(_ -> {
            delivered.countDown();
            exit.await(5, TimeUnit.SECONDS);
        });
        when(store.acquire(any(), eq(1)))
                .thenReturn(List.of(first)).thenReturn(List.of(second)).thenReturn(List.of());
        when(store.renew(any())).thenReturn(true);
        when(store.complete(any(), eq(true))).thenReturn(true);
        final var worker = worker(registry, 8);
        try {
            worker.start();
            assertThat(delivered.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(registry.limits().reserve(1)).isZero();
        } finally {
            exit.countDown();
            worker.stop();
        }
        verify(store).complete(first, true);
        verify(store).complete(second, true);
        assertThat(registry.limits().reserve(2)).isOne();
    }

    @Test
    void customRecurrencesDoNotJoinTheCompletionTransactionOfOtherHandlers() throws Exception {
        beans.registerSingleton("custom", new Task.Recurring("custom", (scheduled, now) -> now, () -> {}));
        final var registry = registry(_ -> {});
        final var custom = new Claim(new TaskKey("custom", "recurring"), UUID.randomUUID(), "null");
        when(store.prepareWorker()).thenReturn(true);
        when(store.acquire(any(), anyInt())).thenReturn(List.of(custom, first)).thenReturn(List.of());
        when(store.renew(any())).thenReturn(true);
        when(store.complete(custom, true)).thenReturn(true);
        when(store.completeBatch(anyList())).thenReturn(Set.of(first.token()));
        final var worker = worker(registry, 2);
        try {
            worker.start();
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                verify(store).complete(custom, true);
                verify(store).completeBatch(List.of(first));
            });
        } finally {
            worker.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"renewal-concurrency=0", "recovery-batch-size=-1", "retry-jitter=-1s",
            "execution-timeouts[mail]=0ms", "payload.max-in-flight-chars=5"})
    void rejectsInvalidBudgets(final String property) {
        final var setting = property.split("=");
        environment.setProperty("chronel." + setting[0], setting[1]);
        assertThatThrownBy(() -> registry(_ -> {})).isInstanceOf(ChronelConfigurationException.class);
    }
}
