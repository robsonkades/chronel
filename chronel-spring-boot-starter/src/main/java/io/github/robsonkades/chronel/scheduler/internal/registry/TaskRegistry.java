package io.github.robsonkades.chronel.scheduler.internal.registry;

import java.io.Writer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.env.Environment;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.AnnotationIntrospector;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

import io.github.robsonkades.chronel.scheduler.Task;
import io.github.robsonkades.chronel.scheduler.exception.AmbiguousTaskException;
import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskDefinitionException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskKeyException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskPayloadException;
import io.github.robsonkades.chronel.scheduler.exception.TaskRegistryException;
import io.github.robsonkades.chronel.scheduler.exception.UnregisteredTaskException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;
import io.github.robsonkades.chronel.scheduler.internal.Schedules;
import io.github.robsonkades.chronel.scheduler.internal.WorkerLimits;

/**
 * Discovers task definitions once all eager singletons are available. Publishes all
 * lookup tables together so producers and workers see the same set of definitions.
 */
public final class TaskRegistry implements SmartInitializingSingleton {
    /**
     * Source of task beans and annotated singleton instances.
     */
    private final ConfigurableListableBeanFactory beans;
    /**
     * Supplies payload limits and resolves annotation placeholders.
     */
    private final Environment environment;
    /**
     * Dedicated mapper with default typing disabled and strict JSON checks.
     */
    private final ObjectMapper mapper;
    /**
     * Payload bound measured in Java string units on both write and read.
     */
    private final int maxPayloadChars;
    /** Capacity shared by all workers using this registry. */
    private final WorkerLimits limits;
    /**
     * Immutable lookup snapshot, absent until singleton discovery succeeds.
     */
    private volatile @Nullable Index index;

    /**
     * Derives a payload mapper without mutating the host mapper. Duplicate fields and trailing tokens are rejected.
     *
     * @param beans       application bean factory
     * @param environment source of application properties and placeholders
     * @param mapper      host mapper whose codecs are retained for payloads
     * @throws ChronelConfigurationException if the configured character limit is not positive
     */
    public TaskRegistry(
            final ConfigurableListableBeanFactory beans,
            final Environment environment,
            final ObjectMapper mapper
    ) {
        this.beans = beans;
        this.environment = environment;
        maxPayloadChars = environment.getProperty("chronel.payload.max-chars", Integer.class, 1_048_576);
        if (maxPayloadChars <= 0) {
            throw new ChronelConfigurationException("chronel.payload.max-chars must be positive");
        }
        limits = new WorkerLimits(environment, maxPayloadChars);
        // Keep application codecs but never inherit global Java class selection for stored data.
        final var builder = mapper.rebuild();
        this.mapper = builder
                .annotationIntrospector(AnnotationIntrospector.pair(
                        new PayloadTypes(),
                        builder.annotationIntrospector()
                ))
                .deactivateDefaultTyping()
                .polymorphicTypeValidator(BasicPolymorphicTypeValidator.builder().build())
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .enable(StreamWriteFeature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .build();
    }

    /**
     * Combines task beans and annotated methods into one immutable routing snapshot.
     * The snapshot becomes visible only after every definition has been validated.
     *
     * @throws TaskRegistryException          if two definitions use the same persistent name
     * @throws InvalidTaskDefinitionException if handler validation or payload type validation fails
     * @throws InvalidScheduleException       if an annotated task has an invalid schedule
     * @throws InvalidTaskKeyException        if a task name is invalid
     */
    @Override
    public void afterSingletonsInstantiated() {
        final var tasks = new ArrayList<>(beans.getBeansOfType(Task.class).values());
        final var routes = new HashMap<String, Route>();
        tasks.addAll(new AnnotatedTasks(environment).discover(beans, routes));
        final var byName = new HashMap<String, Task>();
        final var byInput = new HashMap<Class<?>, List<Task.OneTime<?>>>();
        for (final var task : tasks) {
            if (byName.putIfAbsent(task.name(), task) != null) {
                throw new TaskRegistryException("Duplicate Chronel task name: " + task.name());
            }
            if (task instanceof Task.OneTime<?> typed) {
                PayloadTypes.validateRoot(typed.inputType());
                byInput.computeIfAbsent(typed.inputType(), _ -> new ArrayList<>()).add(typed);
            }
        }
        byInput.replaceAll((_, handlers) -> List.copyOf(handlers));
        index = new Index(Map.copyOf(byName), Map.copyOf(byInput), Map.copyOf(routes));
    }

    /**
     * Requires discovery to finish before any caller snapshots the task names.
     *
     * @return the published lookup indexes
     * @throws TaskRegistryException if called during early bean construction
     */
    private Index definitions() {
        // The gateway snapshots the names once. An undiscovered registry is not an empty one.
        final var snapshot = index;
        if (snapshot == null) {
            throw new TaskRegistryException("Chronel task discovery has not finished");
        }
        return snapshot;
    }

    /**
     * Keeps arbitrary application code outside shared completion locks.
     *
     * @param name registered definition name
     * @return whether successful handlers may join a completion group
     */
    public boolean allowsBatch(final String name) {
        return !(get(name) instanceof Task.Recurring task) || Schedules.builtIn(task.schedule());
    }

    /**
     * Exposes the admission policy for this registry.
     *
     * @return the shared worker budgets
     */
    public WorkerLimits limits() {
        return limits;
    }

    /**
     * Enumerates definitions available for submission, control and local execution.
     *
     * @return an immutable view of registered names
     */
    public Set<String> names() {
        return definitions().byName().keySet();
    }

    /**
     * Looks up the local execution settings for a handler.
     *
     * @param name registered definition name
     * @return the configured route or the default for unqualified, unlimited tasks
     */
    public Route route(final String name) {
        return definitions().routes().getOrDefault(name, Route.DEFAULT);
    }

    /**
     * A task's destination and its optional admission budget. Every worker using
     * this registry sees the same permits, including after a worker restart.
     *
     * @param scheduler Spring selector or an empty string for default routing
     * @param slots     permits for this task name, absent when unrestricted
     */
    public record Route(String scheduler, @Nullable Semaphore slots) {
        /**
         * Shared route for task beans and methods without explicit settings.
         */
        private static final Route DEFAULT = new Route("", null);

        /**
         * Allocates one budget at discovery time for each limited task.
         *
         * @param scheduler      resolved scheduler selector
         * @param maxConcurrency validated per-context limit, zero when unrestricted
         */
        Route(final String scheduler, final int maxConcurrency) {
            this(scheduler, maxConcurrency == 0 ? null : new Semaphore(maxConcurrency));
        }
    }

    /**
     * Resolves the definition used to interpret a stored row.
     *
     * @param name registered definition name
     * @return the registered definition
     * @throws UnregisteredTaskException if the name is unknown
     */
    public Task get(final String name) {
        final var task = definitions().byName().get(name);
        if (task == null) {
            throw new UnregisteredTaskException("Unknown task " + name);
        }
        return task;
    }

    /**
     * Serializes using the registered input type so subtype-only fields need not become part of the stored
     * contract.
     *
     * @param <T>   declared payload type
     * @param task  exact registered definition instance
     * @param input application payload
     * @return the validated JSON payload
     * @throws UnregisteredTaskException   if the supplied definition is not the registered instance
     * @throws InvalidTaskPayloadException for incompatible input, JSON null or excessive length
     */
    public <T> String encode(final Task.OneTime<T> task, final T input) {
        if (get(task.name()) != task) {
            throw new UnregisteredTaskException("Unregistered definition for " + task.name());
        }
        if (!task.inputType().isInstance(input)) {
            throw new InvalidTaskPayloadException("Invalid input for " + task.name());
        }
        final var output = new PayloadWriter(maxPayloadChars);
        mapper.writerFor(task.inputType()).writeValue(output, input);
        final var payload = output.json.toString();
        if ("null".equals(payload)) {
            throw new InvalidTaskPayloadException("Missing task input");
        }
        return payload;
    }

    /** Reject the overflowing chunk before copying it into the JSON buffer. */
    private static final class PayloadWriter extends Writer {
        /** Serialized chunks accepted so far. */
        private final StringBuilder json = new StringBuilder();
        /** Maximum serialized length in UTF-16 code units. */
        private final int limit;

        /**
         * Creates an initially empty bounded destination.
         *
         * @param limit maximum JSON length
         */
        PayloadWriter(final int limit) {
            this.limit = limit;
        }

        /**
         * Checks remaining capacity before copying the next chunk.
         *
         * @param length number of incoming UTF-16 code units
         */
        private void check(final int length) {
            if (length > limit - json.length()) {
                throw new InvalidTaskPayloadException("Task payload exceeds chronel.payload.max-chars");
            }
        }

        @Override
        public void write(final char[] chars, final int offset, final int length) {
            check(length);
            json.append(chars, offset, length);
        }

        @Override
        public void write(final String value, final int offset, final int length) {
            check(length);
            json.append(value, offset, offset + length);
        }

        @Override
        public void flush() {
            // The destination is in memory.
        }

        @Override
        public void close() {
            // No external resources.
        }
    }

    /**
     * Checks the length before decoding.
     *
     * @param payload JSON stored for this instance
     * @throws InvalidTaskPayloadException if the configured character limit is exceeded
     */
    private void checkSize(final String payload) {
        if (payload.length() > maxPayloadChars) {
            throw new InvalidTaskPayloadException("Task payload exceeds chronel.payload.max-chars");
        }
    }

    /**
     * Selects a handler by exact runtime class. Callers with ambiguous matches must supply a definition explicitly.
     *
     * @param input application payload
     * @return the unique matching definition
     * @throws UnregisteredTaskException if no definition matches the input type
     * @throws AmbiguousTaskException    if multiple definitions match the input type
     */
    public Task.OneTime<?> forInput(final Object input) {
        final Class<?> type = Objects.requireNonNull(input, "input").getClass();
        final var matches = definitions().byInput().getOrDefault(type, List.of());
        if (matches.isEmpty()) {
            throw new UnregisteredTaskException("No task registered for " + type.getName());
        }
        if (matches.size() > 1) {
            final var names = matches.stream().map(Task::name).sorted().toList();
            throw new AmbiguousTaskException("Multiple tasks for " + type.getName() + " " + names + ". Supply the Task.OneTime bean explicitly.");
        }
        return matches.getFirst();
    }

    /**
     * Dispatches by persistent name, decoding a payload only for typed definitions.
     *
     * @param claim attempt identified by its key and ownership token
     * @throws Exception if lookup, decoding or handler execution fails
     */
    public void execute(final Claim claim) throws Exception {
        switch (get(claim.key().name())) {
            case Task.Recurring task -> task.handler().run();
            case Task.OneTime<?> task -> decodeAndRun(task, claim.payload());
        }
    }

    /**
     * Decodes with the declared class and invokes the handler on the current thread.
     *
     * @param <T>     declared payload type
     * @param task    typed definition selected by name
     * @param payload JSON stored for this instance
     * @throws Exception if validation, decoding or invocation fails
     */
    private <T> void decodeAndRun(final Task.OneTime<T> task, final String payload) throws Exception {
        checkSize(payload);
        final var input = mapper.readValue(payload, task.inputType());
        if (input == null) {
            throw new InvalidTaskPayloadException("Missing task input");
        }
        task.handler().run(input);
    }

    /**
     * Publishes a consistent view of all three indexes after successful discovery.
     *
     * @param byName  unique definitions keyed by persistent name
     * @param byInput all typed definitions grouped by exact runtime class
     * @param routes  local execution settings keyed by definition name
     */
    private record Index(Map<String, Task> byName, Map<Class<?>, List<Task.OneTime<?>>> byInput,
                         Map<String, Route> routes) {
    }
}
