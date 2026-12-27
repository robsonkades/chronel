package io.github.robsonkades.chronel.scheduler.internal.registry;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import example.HostApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.annotation.ReflectiveRuntimeHintsRegistrar;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import io.github.robsonkades.chronel.scheduler.ChronelScheduled;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskDefinitionException;
import io.github.robsonkades.chronel.scheduler.exception.TaskRegistryException;
import io.github.robsonkades.chronel.scheduler.exception.UnregisteredTaskException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = {HostApplication.class, AnnotatedTasksTest.Definitions.class}, properties = {"chronel.worker-enabled=true", "spring.datasource.url=jdbc:h2:mem:chronel-annotations"})
@DisplayName("Annotated tasks")
class AnnotatedTasksTest {
    record Message(String text) {
    }

    static class Jobs {
        private final LinkedBlockingQueue<String> deliveries = new LinkedBlockingQueue<>();

        @Transactional
        @ChronelTask("deliver")
        public void deliver(final Message message) {
            final var transactional = TransactionSynchronizationManager.isActualTransactionActive();
            deliveries.add(message.text() + "-" + transactional);
        }

        @ChronelScheduled(name = "month-end", cron = "0 0 9 L * ?", zone = "America/Sao_Paulo")
        public void reconcile() {
            deliveries.add("monthly");
        }

        @ChronelScheduled(fixedRate = "${sample.rate:1h}")
        public void report() {
            deliveries.add("hourly");
        }

        @ChronelScheduled(name = "cleanup", fixedDelay = "1h")
        public void clean() {
            deliveries.add("clean");
        }

        String next() throws InterruptedException {
            final var delivery = deliveries.poll(10, TimeUnit.SECONDS);
            if (delivery == null) {
                throw new AssertionError("Timed out waiting for an annotated handler");
            }
            return delivery;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Definitions {
        @Bean
        Jobs jobs() {
            return new Jobs();
        }
    }

    @DisplayName("Registers the handler and the payload constructor and accessor for native images")
    @Test
    void registersNativeTaskHints() throws NoSuchMethodException {
        final var hints = new RuntimeHints();
        new ReflectiveRuntimeHintsRegistrar().registerRuntimeHints(hints, Jobs.class);

        final var reflection = RuntimeHintsPredicates.reflection();
        assertThat(hints).matches(reflection.onMethodInvocation(Jobs.class, "deliver"));
        assertThat(hints).matches(reflection.onConstructorInvocation(Message.class.getDeclaredConstructor(String.class)));
        assertThat(hints).matches(reflection.onMethodInvocation(Message.class, "text"));
    }

    @DisplayName("Exposes task names only after discovery finishes")
    @Test
    void gatewayCannotSnapshotNamesBeforeDiscovery(
            @Autowired final Environment environment,
            @Autowired final ObjectMapper mapper
    ) {
        final var beans = new DefaultListableBeanFactory();
        final var registry = new TaskRegistry(beans, environment, mapper);
        assertThatThrownBy(registry::names).isInstanceOf(TaskRegistryException.class).hasMessageContaining("discovery");
        beans.registerSingleton("jobs", new Jobs());
        registry.afterSingletonsInstantiated();
        assertThat(registry.names()).containsExactlyInAnyOrder("deliver", "month-end", "Jobs.report", "cleanup");
    }

    @DisplayName("Rejects a negative concurrency limit during task discovery")
    @Test
    void rejectsNegativeConcurrency(@Autowired final Environment environment, @Autowired final ObjectMapper mapper) {
        final var beans = new DefaultListableBeanFactory();
        beans.registerSingleton(
                "jobs", new Object() {
                    @ChronelTask(value = "extract", maxConcurrency = -1)
                    public void extract(final Message message) {
                    }
                }
        );
        final var registry = new TaskRegistry(beans, environment, mapper);
        assertThatThrownBy(registry::afterSingletonsInstantiated)
                .isInstanceOf(InvalidTaskDefinitionException.class)
                .hasMessageContaining("maxConcurrency");
    }

    @DisplayName("Delivers accented text within a Spring transaction")
    @Test
    void typedMessageUsesTransactionalProxy(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final Jobs jobs,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        final var key = scheduler.enqueue(new Message("Fatura nº 42 – São Paulo"));
        assertThat(key.name()).isEqualTo("deliver");
        assertThat(UUID.fromString(key.id()).version()).isEqualTo(7);
        assertThat(jobs.next()).isEqualTo("Fatura nº 42 – São Paulo-true");
        await().untilAsserted(() -> assertThat(jdbc.queryForList(
                "select task_id from chronel_task where task_id=?",
                String.class,
                key.id()
        )).isEmpty());
    }

    @DisplayName("Registers annotated schedules alongside explicit task beans")
    @Test
    void annotatedSchedulesCoexistWithExplicitBeans(@Autowired final JdbcTemplate jdbc) {
        await().untilAsserted(() -> {
            final var names = jdbc.queryForList(
                    "select task_name from chronel_task where task_name <> 'deliver'",
                    String.class
            );
            assertThat(names).containsExactlyInAnyOrder("daily", "month-end", "Jobs.report", "cleanup");
        });
    }

    @DisplayName("Preserves the supplied ID for a deferred message")
    @Test
    void explicitIdIsPreservedForDeferredMessages(@Autowired final ChronelScheduler scheduler) {
        final var future = Instant.now().plusSeconds(3600);
        final var deferred = scheduler.schedule(new Message("later"), "specific", future);
        assertThat(deferred).isEqualTo(new TaskKey("deliver", "specific"));
    }

    @DisplayName("Rejects messages with no registered handler")
    @Test
    void rejectsUnknownMessageType(@Autowired final ChronelScheduler scheduler) {
        assertThatThrownBy(() -> scheduler.enqueue(37)).isInstanceOf(UnregisteredTaskException.class);
    }

    @DisplayName("Invokes the monthly closing method when the schedule is due")
    @Test
    void dueMonthlyScheduleInvokesAnnotatedMethod(
            @Autowired final Jobs jobs,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        jdbc.update("update chronel_task set execution_time=? where task_name='month-end'", Instant.EPOCH);
        assertThat(jobs.next()).isEqualTo("monthly");
    }

    @DisplayName("Preserves the message and runs each occurrence in a transaction")
    @Test
    void recurringMessagesKeepThePayloadAndTransaction(
            @Autowired final ChronelScheduler scheduler,
            @Autowired final Jobs jobs,
            @Autowired final JdbcTemplate jdbc
    ) throws Exception {
        final var recurring = scheduler.scheduleRecurring(
                new Message("again"),
                Schedule.fixedDelay(Duration.ofHours(1))
        );
        for (int occurrence = 0; occurrence < 2; occurrence++) {
            jdbc.update("update chronel_task set execution_time=? where task_id=?", Instant.EPOCH, recurring.id());
            assertThat(jobs.next()).isEqualTo("again-true");
            await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "select count(*) from chronel_task where task_id=? and not picked and execution_time > last_success",
                    Integer.class,
                    recurring.id()
            )).isOne());
        }
    }

    static class Invalid {
        @Async
        @ChronelTask("async")
        void asynchronous(final String value) {
            throw new AssertionError("Unexpected asynchronous invocation with " + value);
        }

        @ChronelTask("abstract")
        void abstractType(final Number input) {
            throw new AssertionError("Unexpected abstract input " + input);
        }

        @ChronelScheduled(fixedRate = "10s", fixedDelay = "10s")
        void conflicting() {
            throw new AssertionError("Conflicting schedules must fail discovery");
        }

        @ChronelScheduled(fixedRate = "invalid")
        void invalidInterval() {
            throw new AssertionError("An invalid interval must fail discovery");
        }

        @ChronelTask("missing")
        void missing() {
            throw new AssertionError("Missing input must fail discovery");
        }
    }

    @DisplayName("Rejects asynchronous handlers and abstract input types")
    @Test
    void rejectsAsynchronousHandlersAndAbstractInputs(@Autowired final Environment environment) throws Exception {
        final var discovery = new AnnotatedTasks(environment);
        final var invalid = new Invalid();
        final var async = Invalid.class.getDeclaredMethod("asynchronous", String.class);
        final var abstractInput = Invalid.class.getDeclaredMethod("abstractType", Number.class);
        assertThatThrownBy(() -> discovery.definition(invalid, async))
                .isInstanceOf(InvalidTaskDefinitionException.class)
                .hasMessageContaining("@Async");
        assertThatThrownBy(() -> discovery.definition(invalid, abstractInput))
                .isInstanceOf(InvalidTaskDefinitionException.class)
                .hasMessageContaining("concrete reference");
    }

    @DisplayName("Preserves the parsing error when an annotated interval is invalid")
    @Test
    void invalidIntervalRetainsTheParsingFailure(@Autowired final Environment environment) throws Exception {
        final var discovery = new AnnotatedTasks(environment);
        final var method = Invalid.class.getDeclaredMethod("invalidInterval");

        assertThatThrownBy(() -> discovery.definition(new Invalid(), method))
                .isInstanceOf(InvalidScheduleException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    @DisplayName("Rejects conflicting schedules and missing input parameters")
    @Test
    void rejectsConflictingSchedulesAndMissingInputs(@Autowired final Environment environment) throws Exception {
        final var discovery = new AnnotatedTasks(environment);
        final var invalid = new Invalid();
        final var conflicting = Invalid.class.getDeclaredMethod("conflicting");
        final var missing = Invalid.class.getDeclaredMethod("missing");
        assertThatThrownBy(() -> discovery.definition(invalid, conflicting))
                .isInstanceOf(InvalidScheduleException.class)
                .hasMessageContaining("exactly one");
        assertThatThrownBy(() -> discovery.definition(invalid, missing))
                .isInstanceOf(InvalidTaskDefinitionException.class)
                .hasMessageContaining("concrete reference");
    }
}
