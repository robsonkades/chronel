package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.ObjectMapper;

import io.github.robsonkades.chronel.scheduler.ChronelProperties;
import io.github.robsonkades.chronel.scheduler.Task;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CompletionIsolationTest {
    @Test
    void excludesInvalidRecurrencesAndStillPropagatesPersistenceErrors() {
        final var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("mail", new Task.OneTime<>("mail", Integer.class, _ -> {}));
        final var registry = new TaskRegistry(beans, new MockEnvironment(), new ObjectMapper());
        registry.afterSingletonsInstantiated();
        final var gateway = mock(TaskGateway.class);
        final var batch = mock(TaskGateway.Batch.class);
        final var minute = Duration.ofMinutes(1);
        final var store = new TaskStore(gateway, registry, new ChronelProperties(
                minute, minute, minute.multipliedBy(2), minute, 3, 4, 4, ChronelProperties.Acquisition.AUTO, true
        ));
        final var valid = new Claim(new TaskKey("mail", "valid"), UUID.randomUUID(), "1");
        final var broken = new Claim(new TaskKey("mail", "broken"), UUID.randomUUID(), "2");
        final var page = List.of(broken, valid);
        when(gateway.batch()).thenReturn(Optional.of(batch));
        when(gateway.now()).thenReturn(Instant.EPOCH);
        when(batch.lockAll(page)).thenReturn(List.of(
                new TaskGateway.Batch.Locked(broken, Instant.EPOCH, Instant.EPOCH, "delay invalid"),
                new TaskGateway.Batch.Locked(valid, Instant.EPOCH, Instant.EPOCH, null)
        ));

        assertThat(store.completeBatch(page)).containsExactly(valid.token());
        verify(batch).delete(List.of(valid));
        verify(batch).rearm(List.of(), Instant.EPOCH);

        final var failure = new DataIntegrityViolationException("failed write");
        doThrow(failure).when(batch).delete(List.of(valid));
        assertThatThrownBy(() -> store.completeBatch(page)).isSameAs(failure);
    }
}
