package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import tools.jackson.databind.ObjectMapper;

import io.github.robsonkades.chronel.scheduler.ChronelProperties;
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BatchCapacityTest {
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    private final TaskStore store = mock(TaskStore.class);
    private final PollSignal signal = spy(new PollSignal());
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch started = new CountDownLatch(2);
    private final CountDownLatch slow = new CountDownLatch(1);
    private final CountDownLatch replacement = new CountDownLatch(1);

    private static Claim claim(final int input) {
        return new Claim(new TaskKey("job", Integer.toString(input)), UUID.randomUUID(), Integer.toString(input));
    }

    @ChronelTask(value = "job", maxConcurrency = 16)
    public void handle(final Integer input) throws InterruptedException {
        started.countDown();
        if (input == 100) {
            slow.countDown();
            release.await(8, TimeUnit.SECONDS);
        } else if (input == 101) {
            replacement.countDown();
        }
    }

    private TaskRegistry registry(final int slots) {
        beans.registerSingleton("jobs", this);
        final var environment = new MockEnvironment()
                .withProperty("chronel.payload.max-chars", "3")
                .withProperty("chronel.payload.max-in-flight-chars", Integer.toString(3 * slots));
        final var registry = new TaskRegistry(beans, environment, new ObjectMapper());
        registry.afterSingletonsInstantiated();
        when(store.prepareWorker()).thenReturn(true);
        when(store.renew(any())).thenReturn(true);
        return registry;
    }

    private TaskWorker worker(final TaskRegistry registry, final int slots) {
        final var settings = new ChronelProperties(
                Duration.ofMinutes(1), Duration.ofMillis(100), Duration.ofSeconds(4), Duration.ofSeconds(1),
                2, slots, slots, ChronelProperties.Acquisition.AUTO, true
        );
        return new TaskWorker(store, registry, settings, signal, beans, NoOpChronelMetrics.INSTANCE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void wakesOncePerActualBatchAndRestoresAllCapacityEvenOnRollback(final boolean rollback) throws Exception {
        final var page = IntStream.range(200, 216).mapToObj(BatchCapacityTest::claim).toList();
        final var registry = registry(page.size());
        final var transactions = new AtomicInteger();
        final var refilled = new CountDownLatch(1);
        when(store.acquire(any(), anyInt())).thenReturn(page).thenAnswer(call -> {
            if ((int) call.getArgument(1) == page.size()) {
                refilled.countDown();
            }
            return List.of();
        });
        when(store.completeBatch(anyList())).thenAnswer(call -> {
            transactions.incrementAndGet();
            if (rollback) {
                throw new IllegalStateException("rollback");
            }
            final List<Claim> claims = call.getArgument(0);
            return claims.stream().map(Claim::token).collect(Collectors.toSet());
        });
        final var worker = worker(registry, page.size());
        try {
            worker.start();
            assertThat(refilled.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            worker.stop();
        }
        // Shutdown wakes the poller once, independently of completion.
        verify(signal, times(transactions.get() + 1)).wake();
        assertThat(registry.route("job").slots().availablePermits()).isEqualTo(page.size());
        assertThat(registry.limits().reserve(page.size())).isEqualTo(page.size());
    }

    @Test
    void keepsCapacityAndRenewsWhileShutdownDrainsABlockedCommit() throws Exception {
        final var registry = registry(2);
        final var page = List.of(claim(201), claim(202));
        final var committing = new CountDownLatch(1);
        final var renewing = new CountDownLatch(1);
        final var finish = new CountDownLatch(1);
        when(store.acquire(any(), anyInt())).thenReturn(page).thenReturn(List.of());
        when(store.completeBatch(anyList())).thenAnswer(call -> {
            committing.countDown();
            finish.await(8, TimeUnit.SECONDS);
            final List<Claim> claims = call.getArgument(0);
            return claims.stream().map(Claim::token).collect(Collectors.toSet());
        });
        final var worker = worker(registry, 2);
        when(store.renew(any())).thenAnswer(_ -> {
            if (!worker.isRunning()) {
                renewing.countDown();
            }
            return true;
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.start();
            try {
                assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(committing.await(3, TimeUnit.SECONDS)).isTrue();
                final var drain = executor.submit(() -> worker.stop());
                assertThat(renewing.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(drain.isDone()).isFalse();
                assertThat(registry.route("job").slots().availablePermits()).isEqualTo(14);
                assertThat(registry.limits().reserve(1)).isZero();
                finish.countDown();
                drain.get(3, TimeUnit.SECONDS);
            } finally {
                finish.countDown();
                worker.stop();
            }
        }
        assertThat(registry.route("job").slots().availablePermits()).isEqualTo(16);
        assertThat(registry.limits().reserve(2)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refillsTheFastSlotWhileItsSiblingIsStillRunning(final boolean external) throws Exception {
        final var host = new ThreadPoolTaskScheduler();
        if (external) {
            host.setPoolSize(2);
            host.initialize();
            beans.registerSingleton("taskScheduler", host);
        }
        final var registry = registry(2);
        final var fast = claim(200);
        final var blocked = claim(100);
        final var next = claim(101);
        when(store.acquire(any(), eq(2))).thenReturn(List.of(fast, blocked)).thenReturn(List.of());
        when(store.acquire(any(), eq(1))).thenReturn(List.of(next)).thenReturn(List.of());
        when(store.completeBatch(List.of(fast))).thenReturn(Set.of(fast.token()));
        when(store.completeBatch(List.of(blocked))).thenReturn(Set.of(blocked.token()));
        when(store.complete(next, true)).thenReturn(true);
        final var worker = worker(registry, 2);
        try {
            worker.start();
            assertThat(slow.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(replacement.await(3, TimeUnit.SECONDS)).isTrue();
            verify(store).completeBatch(List.of(fast));
        } finally {
            release.countDown();
            worker.stop();
            host.shutdown();
        }
        verify(store).completeBatch(List.of(blocked));
        verify(store).complete(next, true);
        assertThat(registry.route("job").slots().availablePermits()).isEqualTo(16);
        assertThat(registry.limits().reserve(2)).isEqualTo(2);
    }
}
