package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.List;
import java.util.UUID;

import example.HostApplication.Invoice;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.env.StandardEnvironment;
import tools.jackson.databind.ObjectMapper;

import io.github.robsonkades.chronel.scheduler.ChronelTask;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.metrics.NoOpChronelMetrics;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@DisplayName("Acquisition capacity across independent pollers")
class SchedulerPoolTest {
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();

    static class Jobs {
        @ChronelTask(value = "invoice", maxConcurrency = 2)
        public void send(final Invoice invoice) {
        }
    }

    private SchedulerPool.Selection selection(final TaskRegistry registry, final TaskStore store) {
        return SchedulerPool.prepare(new SchedulerResolver(beans), registry, store, NoOpChronelMetrics.INSTANCE, 1024).getFirst();
    }

    @Test
    @DisplayName("Reserves before querying and returns unused slots on failure and partial acquisition")
    void returnsUnusedReservations() {
        beans.registerSingleton("jobs", new Jobs());
        final var registry = new TaskRegistry(beans, new StandardEnvironment(), new ObjectMapper());
        registry.afterSingletonsInstantiated();
        final var store = mock(TaskStore.class);
        final var peerStore = mock(TaskStore.class);
        final var first = selection(registry, store);
        final var peer = selection(registry, peerStore);
        final var worker = UUID.randomUUID();
        final var other = UUID.randomUUID();
        final var claim = new Claim(new TaskKey("invoice", "order-1"), UUID.randomUUID(), "{}");
        when(store.acquire(worker, 2)).thenAnswer(_ -> {
            // Interleave the other poller's scan before this transaction returns.
            assertThat(peer.acquire(peerStore, other, 512)).isEmpty();
            verifyNoInteractions(peerStore);
            throw new IllegalStateException("Acquisition failed");
        });
        assertThatThrownBy(() -> first.acquire(store, worker, 512)).isInstanceOf(IllegalStateException.class).hasMessage("Acquisition failed");
        when(peerStore.acquire(other, 2)).thenReturn(List.of(claim));
        assertThat(peer.acquire(peerStore, other, 512)).containsExactly(claim);
        assertThat(first.acquire(store, worker, 512)).isEmpty();
        verify(store).acquire(worker, 1);
        peer.released(1);
        final var slots = registry.route("invoice").slots();
        assertThat(slots).isNotNull();
        assertThat(slots.availablePermits()).isEqualTo(2);
    }

    @Test
    @DisplayName("An unrestricted definition keeps the full batch on every worker without extra database filters")
    void preservesUnrestrictedAcquisition() {
        final var registry = new InvoiceTask(_ -> {
        }).registry;
        final var store = mock(TaskStore.class);
        for (int i = 0; i < 4; i++) {
            final var worker = UUID.randomUUID();
            final var selection = selection(registry, store);
            assertThat(selection.acquire(store, worker, 512)).isEmpty();
            verify(store).acquire(worker, 512);
        }
        assertThat(registry.route("invoice").slots()).isNull();
        verifyNoMoreInteractions(store);
    }
}
