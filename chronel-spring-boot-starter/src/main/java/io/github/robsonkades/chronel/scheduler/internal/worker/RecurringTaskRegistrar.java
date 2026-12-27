package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.Set;

import io.github.robsonkades.chronel.scheduler.Task;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.internal.persistence.TaskStore;
import io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry;

/**
 * Materializes missing static recurrences before the first poll.
 *
 * @param store    worker transaction boundary
 * @param registry local task definitions and payload codecs
 */
record RecurringTaskRegistrar(TaskStore store, TaskRegistry registry) {
    /**
     * Checks at most 512 names per lookup and preserves existing rows, including paused ones.
     */
    void registerAll() {
        final var names = registry
                .names()
                .stream()
                .filter(name -> registry.get(name) instanceof Task.Recurring)
                .toList();
        // Bound the number of bind parameters, including on SQL Server.
        for (int i = 0; i < names.size(); i += 512) {
            final var page = names.subList(i, Math.min(i + 512, names.size()));
            final Set<String> existing = page.size() == 1 ? Set.of() : store.registered(page);
            for (final var name : page) {
                if (!existing.contains(name)) {
                    register((Task.Recurring) registry.get(name));
                }
            }
        }
    }

    /**
     * Accepts a concurrent registration only when a fresh lookup finds the expected row.
     *
     * @param recurring payload-free definition to materialize
     */
    private void register(final Task.Recurring recurring) {
        try {
            store.register(recurring);
        } catch (final RuntimeException failure) {
            final var key = new TaskKey(recurring.name(), "recurring");
            if (!store.exists(key)) {
                throw failure;
            }
        }
    }
}
