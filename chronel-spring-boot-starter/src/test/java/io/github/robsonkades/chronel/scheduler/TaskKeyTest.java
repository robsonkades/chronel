package io.github.robsonkades.chronel.scheduler;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskKeyException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Task keys")
class TaskKeyTest {
    @DisplayName("Accepts lengths of 1 and 128 characters and all supported separators")
    @Test
    void acceptsBothLengthLimitsAndSupportedSeparators() {
        final var prefix = "tenant_42:invoice.2026-";
        final var id = prefix + "9".repeat(128 - prefix.length());
        assertThat(new TaskKey("a", id).id()).isEqualTo(id);
        assertThat(new TaskKey(id, "1").name()).isEqualTo(id);
    }

    @DisplayName("Rejects names and IDs longer than 128 characters")
    @Test
    void rejectsOverlongComponents() {
        final var tooLong = "a".repeat(129);
        assertThatThrownBy(() -> new TaskKey("invoice", tooLong)).isInstanceOf(InvalidTaskKeyException.class);
        assertThatThrownBy(() -> new TaskKey(tooLong, "order-42")).isInstanceOf(InvalidTaskKeyException.class);
    }

    @DisplayName("Rejects empty values and invalid characters in either key component")
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"", " ", " invoice", "invoice ", "invoice/42", "ação", "order\n42"})
    void rejectsInvalidCharactersInEitherComponent(final String invalid) {
        assertThatThrownBy(() -> new TaskKey("invoice", invalid)).isInstanceOf(InvalidTaskKeyException.class);
        assertThatThrownBy(() -> new TaskKey(invalid, "order-42")).isInstanceOf(InvalidTaskKeyException.class);
    }
}
