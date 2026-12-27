package io.github.robsonkades.chronel.scheduler.internal.registry;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.InvalidDefinitionException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

import io.github.robsonkades.chronel.scheduler.Task;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskDefinitionException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskKeyException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskPayloadException;
import io.github.robsonkades.chronel.scheduler.internal.Claim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;

@DisplayName("Task payload validation and privacy")
class PayloadPolicyTest {
    record Input(@JsonProperty("n") int value) {
    }

    record Attributes(Map<Object, String> items) {
    }

    private final AtomicReference<@Nullable Input> seen = new AtomicReference<>();
    private final Task.OneTime<Input> task = new Task.OneTime<>("fixture", Input.class, seen::set);
    private final TaskKey key = new TaskKey(task.name(), "private-id");

    private TaskRegistry registry(final int limit) {
        final var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("fixture", task);
        final var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("test", Map.of("chronel.payload.max-chars", limit)));
        final var registry = new TaskRegistry(beans, env, new ObjectMapper());
        registry.afterSingletonsInstantiated();
        return registry;
    }

    @DisplayName("Delivers a payload exactly at the character limit")
    @Test
    void acceptsPayloadAtTheLimit() throws Exception {
        final var registry = registry(7);
        final var input = new Input(1);
        final var json = registry.encode(task, input);
        assertThat(json).isEqualTo("{\"n\":1}");

        registry.execute(new Claim(key, UUID.randomUUID(), json));

        assertThat(seen.get()).isEqualTo(input);
    }

    @DisplayName("Rejects a submission one character over the limit")
    @Test
    void rejectsOversizedSubmission() {
        final var registry = registry(7);
        assertThatThrownBy(() -> registry.encode(task, new Input(10)))
                .isInstanceOf(InvalidTaskPayloadException.class)
                .hasMessageContaining("chronel.payload.max-chars");
    }

    @Test
    void rejectsLargeStringsDuringEncodingBeforeMoreFieldsAreWritten() {
        final var large = new Task.OneTime<>("large", String.class, _ -> {});
        final var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("large", large);
        final var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("test", Map.of("chronel.payload.max-chars", 8192)));
        final var registry = new TaskRegistry(beans, env, new ObjectMapper());
        registry.afterSingletonsInstantiated();
        assertThatThrownBy(() -> registry.encode(large, "x".repeat(100_000)))
                .isInstanceOf(InvalidTaskPayloadException.class)
                .hasMessageContaining("chronel.payload.max-chars");
    }

    @DisplayName("Rejects an oversized stored payload before invoking the handler")
    @Test
    void rejectsOversizedStoredPayload() {
        final var registry = registry(7);
        final var claim = new Claim(key, UUID.randomUUID(), "{\"n\":10}");

        assertThatThrownBy(() -> registry.execute(claim))
                .isInstanceOf(InvalidTaskPayloadException.class)
                .hasMessageContaining("chronel.payload.max-chars");
        assertThat(seen.get()).isNull();
    }

    @DisplayName("Rejects zero and negative payload limits")
    @ParameterizedTest(name = "limit = {0}")
    @ValueSource(ints = {0, -1})
    void rejectsNonPositiveLimits(final int limit) {
        assertThatThrownBy(() -> registry(limit))
                .isInstanceOf(ChronelConfigurationException.class)
                .hasMessageContaining("chronel.payload.max-chars");
    }

    @DisplayName("Rejects duplicate JSON keys on submission and preserves the application's ObjectMapper settings")
    @Test
    void rejectsDuplicateJsonKeysOnSubmissionWithoutChangingTheHostMapper() {
        final var host = JsonMapper.builder().disable(StreamWriteFeature.STRICT_DUPLICATE_DETECTION).build();
        final var beans = new DefaultListableBeanFactory();
        final var definition = new Task.OneTime<>("attributes", Attributes.class, _ -> fail("Unexpected delivery"));
        beans.registerSingleton("attributes", definition);
        final var registry = new TaskRegistry(beans, new StandardEnvironment(), host);
        registry.afterSingletonsInstantiated();

        final var input = new Attributes(Map.of(1, "integer", "1", "string"));
        assertThatThrownBy(() -> registry.encode(definition, input))
                .isInstanceOf(JacksonException.class)
                .hasMessageContaining("Duplicate");
        assertThat(host.isEnabled(StreamWriteFeature.STRICT_DUPLICATE_DETECTION)).isFalse();
    }

    @DisplayName("Rejects null input before invoking the handler")
    @Test
    void rejectsNullInput() {
        final var registry = registry(256);
        final var claim = new Claim(key, UUID.randomUUID(), "null");

        assertThatThrownBy(() -> registry.execute(claim))
                .isInstanceOf(InvalidTaskPayloadException.class)
                .hasMessageContaining("Missing task input");
        assertThat(seen.get()).isNull();
    }

    @DisplayName("Rejects duplicate keys, incomplete JSON, and trailing values before invoking the handler")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"{\"n\":1,\"n\":2}", "{\"n\":1} {}", "{\"n\":"})
    void rejectsInvalidJsonBeforeCallingTheHandler(final String json) {
        final var registry = registry(256);
        final var claim = new Claim(key, UUID.randomUUID(), json);

        assertThatThrownBy(() -> registry.execute(claim)).isInstanceOf(JacksonException.class);
        assertThat(seen.get()).isNull();
    }

    static class PublicFields {
        public int number = 7;
    }

    static final class ExtendedFields extends PublicFields {
        public String internal = "private-detail";
    }

    @DisplayName("Serializes only declared fields and preserves the application's mapper settings")
    @Test
    void usesDeclaredFieldsAndLeavesApplicationTypingAndParsingSettingsAlone() throws Exception {
        final var host = JsonMapper
                .builder()
                .disable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .activateDefaultTyping(
                        BasicPolymorphicTypeValidator
                                .builder()
                                .allowIfBaseType(PublicFields.class)
                                .build(), DefaultTyping.NON_FINAL
                )
                .build();
        final var beans = new DefaultListableBeanFactory();
        final var delivered = new AtomicReference<@Nullable PublicFields>();
        final var fields = new Task.OneTime<>("fixture", PublicFields.class, delivered::set);
        beans.registerSingleton("fixture", fields);
        final var registry = new TaskRegistry(beans, new StandardEnvironment(), host);
        registry.afterSingletonsInstantiated();
        final var json = registry.encode(fields, new ExtendedFields());
        assertThat(json).isEqualTo("{\"number\":7}");
        registry.execute(new Claim(key, UUID.randomUUID(), json));
        assertThat(delivered.get()).isExactlyInstanceOf(PublicFields.class);
        assertThat(host.isEnabled(StreamReadFeature.STRICT_DUPLICATE_DETECTION)).isFalse();
        assertThat(host.writerFor(PublicFields.class).writeValueAsString(new ExtendedFields())).contains(
                "ExtendedFields",
                "private-detail"
        );
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
    record ClassTagged(int value) {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.MINIMAL_CLASS)
    record MinimalClassTagged(int value) {
    }

    @DisplayName("Rejects class names as type IDs during task registration")
    @Test
    void registrationRejectsClassNameTypingBeforeAnySubmission() {
        assertRegistrationRejected(ClassTagged.class);
        assertRegistrationRejected(MinimalClassTagged.class);
    }

    private <T> void assertRegistrationRejected(final Class<T> type) {
        final var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("fixture", new Task.OneTime<>("fixture", type, _ -> fail("Unexpected delivery")));
        final var registry = new TaskRegistry(beans, new StandardEnvironment(), new ObjectMapper());
        assertThatThrownBy(registry::afterSingletonsInstantiated)
                .isInstanceOf(InvalidTaskDefinitionException.class)
                .hasMessageContaining("Class name type IDs");
    }

    record Wrapper(ClassTagged input) {
    }

    @DisplayName("Prevents nested metadata from selecting a runtime class")
    @Test
    void nestedClassNameMetadataCannotSelectTheRuntimeType() {
        final var beans = new DefaultListableBeanFactory();
        final var delivered = new AtomicReference<@Nullable Wrapper>();
        final var definition = new Task.OneTime<>("fixture", Wrapper.class, delivered::set);
        beans.registerSingleton("fixture", definition);
        final var host = new ObjectMapper();
        final var registry = new TaskRegistry(beans, new StandardEnvironment(), host);
        registry.afterSingletonsInstantiated();
        final var input = new Wrapper(new ClassTagged(7));
        assertThatThrownBy(() -> registry.encode(definition, input))
                .isInstanceOf(DatabindException.class)
                .hasMessageContaining("Class name type IDs");
        final var json = host.writeValueAsString(input);
        assertThat(json).contains(ClassTagged.class.getName());
        assertThatThrownBy(() -> registry.execute(new Claim(key, UUID.randomUUID(), json)))
                .isInstanceOf(InvalidDefinitionException.class)
                .hasMessageContaining("Class name type IDs");
        assertThat(delivered.get()).isNull();
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME)
    @JsonSubTypes(@JsonSubTypes.Type(value = NamedInput.class, name = "number"))
    interface Named {
    }

    record NamedInput(int value) implements Named {
    }

    @DisplayName("Preserves registered subtypes identified by logical names across serialization and deserialization")
    @Test
    void registeredLogicalTypeNamesStillRoundTrip() throws Exception {
        final var beans = new DefaultListableBeanFactory();
        final var delivered = new AtomicReference<@Nullable Named>();
        final var definition = new Task.OneTime<>("fixture", Named.class, delivered::set);
        beans.registerSingleton("fixture", definition);
        final var registry = new TaskRegistry(beans, new StandardEnvironment(), new ObjectMapper());
        registry.afterSingletonsInstantiated();
        final var input = new NamedInput(9);
        final var json = registry.encode(definition, input);
        assertThat(json).contains("number").doesNotContain(NamedInput.class.getName());
        registry.execute(new Claim(key, UUID.randomUUID(), json));
        assertThat(delivered.get()).isEqualTo(input);
    }

    @DisplayName("Keeps payloads, task IDs, and tokens out of diagnostics")
    @Test
    void diagnosticsDoNotExposeRowData() {
        final var claim = new Claim(key, UUID.randomUUID(), "private-payload");
        assertThat(claim.toString())
                .contains("fixture")
                .doesNotContain(key.id(), claim.token().toString(), claim.payload());
        assertThatThrownBy(() -> new TaskKey("fixture", "private-id\n"))
                .isInstanceOf(InvalidTaskKeyException.class)
                .hasMessageNotContaining("private-id");
    }
}
