package io.github.robsonkades.chronel.scheduler.internal.registry;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.jspecify.annotations.Nullable;
import org.springframework.core.annotation.AnnotatedElementUtils;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.Annotated;
import tools.jackson.databind.introspect.NopAnnotationIntrospector;

import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskDefinitionException;

/**
 * Rejects Java class selectors in declared and nested JSON types before dispatch.
 */
final class PayloadTypes extends NopAnnotationIntrospector {
    /**
     * Creates the validation layer placed before the application's annotation introspector.
     */
    PayloadTypes() {
    }

    /**
     * Checks the declared payload type during registry initialization.
     *
     * @param type handler input class
     * @throws InvalidTaskDefinitionException for class-based type IDs
     */
    static void validateRoot(final Class<?> type) {
        validate(AnnotatedElementUtils.findMergedAnnotation(type, JsonTypeInfo.class));
    }

    /**
     * Allows logical type names while rejecting class-name metadata.
     *
     * @param info Jackson type annotation, or {@code null} when absent
     * @throws InvalidTaskDefinitionException for full or minimal class names
     */
    private static void validate(final @Nullable JsonTypeInfo info) {
        if (info != null && (info.use() == JsonTypeInfo.Id.CLASS || info.use() == JsonTypeInfo.Id.MINIMAL_CLASS)) {
            throw new InvalidTaskDefinitionException("Class name type IDs are unsupported for task payloads");
        }
    }

    /**
     * Checks nested type metadata and delegates logical type handling to the next introspector.
     *
     * @param config    active Jackson mapping configuration
     * @param annotated class or member being inspected
     * @return {@code null} to let the host introspector supply the mapping
     * @throws InvalidTaskDefinitionException for Java class-name type identifiers
     */
    @Override
    public JsonTypeInfo.@Nullable Value findPolymorphicTypeInfo(
            final MapperConfig<?> config,
            final Annotated annotated
    ) {
        validate(annotated.getAnnotation(JsonTypeInfo.class));
        // Leave logical type names and application codecs to the host introspector.
        return null;
    }
}
