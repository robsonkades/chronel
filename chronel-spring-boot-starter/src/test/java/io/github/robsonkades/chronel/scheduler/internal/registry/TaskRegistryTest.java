package io.github.robsonkades.chronel.scheduler.internal.registry;

import java.util.ArrayList;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.env.StandardEnvironment;
import tools.jackson.databind.ObjectMapper;

import io.github.robsonkades.chronel.scheduler.Task;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.exception.AmbiguousTaskException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskDefinitionException;
import io.github.robsonkades.chronel.scheduler.exception.TaskRegistryException;
import io.github.robsonkades.chronel.scheduler.exception.UnregisteredTaskException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Task registration and input type resolution")
class TaskRegistryTest {
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    private final TaskRegistry registry = new TaskRegistry(beans, new StandardEnvironment(), new ObjectMapper());

    @DisplayName("Requires the boxed Integer type for an integer input")
    @Test
    void primitiveInputMustUseItsBoxedClass() {
        final var invoices = new ArrayList<Integer>();
        assertThatThrownBy(() -> new Task.OneTime<>("invoice", int.class, invoices::add))
                .isInstanceOf(InvalidTaskDefinitionException.class)
                .hasMessageContaining("reference type");

        final var invoice = new Task.OneTime<>("invoice", Integer.class, invoices::add);
        beans.registerSingleton("invoice", invoice);
        registry.afterSingletonsInstantiated();

        assertThat(registry.forInput(42)).isSameAs(invoice);
        assertThat(registry.encode(invoice, 42)).isEqualTo("42");
    }

    @DisplayName("Infers a task only from an exact runtime type match")
    @Test
    void inferenceMatchesOnlyTheExactRuntimeClass() {
        final var amounts = new ArrayList<Number>();
        final var number = new Task.OneTime<>("number", Number.class, amounts::add);
        final var integer = new Task.OneTime<>("integer", Integer.class, amounts::add);
        beans.registerSingleton("number", number);
        beans.registerSingleton("integer", integer);
        registry.afterSingletonsInstantiated();

        assertThat(registry.forInput(42)).isSameAs(integer);
        assertThatThrownBy(() -> registry.forInput(42L))
                .isInstanceOf(UnregisteredTaskException.class)
                .hasMessageContaining(Long.class.getName());
        assertThat(registry.encode(number, 42L)).isEqualTo("42");
    }

    @DisplayName("Allows explicit routing when two tasks accept the same input type")
    @Test
    void ambiguityOnlyAffectsInferredSubmissions() throws Exception {
        final var notifications = new ArrayList<String>();
        final var archives = new ArrayList<String>();
        final var notify = new Task.OneTime<>("notify", String.class, notifications::add);
        final var archive = new Task.OneTime<>("archive", String.class, archives::add);
        beans.registerSingleton("notify", notify);
        beans.registerSingleton("archive", archive);
        registry.afterSingletonsInstantiated();

        final var message = "Fatura 42 paga";
        assertThatThrownBy(() -> registry.forInput(message))
                .isInstanceOf(AmbiguousTaskException.class)
                .hasMessageContaining("[archive, notify]")
                .hasMessageContaining("Task.OneTime");

        final var key = new TaskKey(archive.name(), "invoice-42");
        registry.execute(new Claim(key, UUID.randomUUID(), registry.encode(archive, message)));

        assertThat(archives).containsExactly(message);
        assertThat(notifications).isEmpty();
    }

    @DisplayName("Rejects duplicate names before publishing any task definitions")
    @Test
    void duplicateNamesFailBeforePublishingAnyDefinitions() {
        final var invoices = new ArrayList<Integer>();
        final var receipts = new ArrayList<String>();
        beans.registerSingleton("invoice", new Task.OneTime<>("billing", Integer.class, invoices::add));
        beans.registerSingleton("receipt", new Task.OneTime<>("billing", String.class, receipts::add));

        assertThatThrownBy(registry::afterSingletonsInstantiated)
                .isInstanceOf(TaskRegistryException.class)
                .hasMessageContaining("billing");
        assertThatThrownBy(registry::names).isInstanceOf(TaskRegistryException.class);
    }
}
