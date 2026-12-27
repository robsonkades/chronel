package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Grouped task completion")
class CompletionGroupTest {
    private final Claim first = new Claim(new TaskKey("invoice", "order-42"), UUID.randomUUID(), "{\"number\":42}");
    private final Claim late = new Claim(new TaskKey("invoice", "order-43"), UUID.randomUUID(), "{\"number\":43}");
    private final TaskStore store = mock(TaskStore.class);

    @Test
    void onlyTheLastParticipantReleasesTheWholeBatchIncludingUnconfirmedTokens() {
        final var group = new CompletionGroup(2);
        final var batch = group.join(first);
        assertThat(group.join(late)).isSameAs(batch);
        when(store.completeBatch(List.of(first, late))).thenReturn(Set.of(first.token()));

        assertThat(batch.complete(store, first)).isTrue();
        assertThat(batch.leave()).isEmpty();
        assertThat(batch.complete(store, late)).isFalse();
        assertThat(batch.leave()).containsExactly(first, late);
    }

    @DisplayName("Accepts only valid tokens when another handler finishes during a commit")
    @Test
    void aSlowHandlerCanFinishDuringAnEarlierCommitAndOnlyLiveTokensSucceed() throws InterruptedException, ExecutionException, TimeoutException {
        final var group = new CompletionGroup(2);
        final var committing = new CountDownLatch(1);
        final var release = new CountDownLatch(1);
        when(store.completeBatch(anyList())).thenAnswer(call -> {
            final List<Claim> claims = call.getArgument(0);
            if (claims.contains(first)) {
                committing.countDown();
                assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(claims).containsExactly(first);
                return Set.of(first.token());
            }
            assertThat(claims).containsExactly(late);
            return Set.of();
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            final var initial = pool.submit(() -> group.join(first).complete(store, first));
            try {
                assertThat(committing.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(pool.submit(() -> group.join(late).complete(store, late)).get(5, TimeUnit.SECONDS)).isFalse();
                assertThat(initial.isDone()).isFalse();
            } finally {
                release.countDown();
            }
            assertThat(initial.get(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @DisplayName("Reports a rolled-back batch as failed and allows the next batch to commit")
    @Test
    void aRolledBackBatchDoesNotReportSuccessOrPoisonALaterCommit() {
        final var group = new CompletionGroup(2);
        when(store.completeBatch(anyList()))
                .thenThrow(new IllegalStateException("rollback"))
                .thenReturn(Set.of(late.token()));
        assertThatThrownBy(() -> group.join(first).complete(store, first))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("rollback");
        assertThat(group.join(late).complete(store, late)).isTrue();
    }
}
