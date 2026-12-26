package io.github.robsonkades.chronel.scheduler.internal.registry;

import java.lang.reflect.Method;

import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.ReflectionHints;
import org.springframework.aot.hint.annotation.SimpleReflectiveProcessor;

/**
 * Registers annotated handlers for invocation and their payloads for JSON binding in native images.
 */
public final class TaskReflectiveProcessor extends SimpleReflectiveProcessor {
    /**
     * Collects constructors and accessors for the payload and its nested types.
     */
    private final BindingReflectionHintsRegistrar binding = new BindingReflectionHintsRegistrar();

    /**
     * Creates the processor used during Spring AOT analysis.
     */
    public TaskReflectiveProcessor() {
    }

    /**
     * Preserves reflective invocation and adds the payload binding metadata.
     *
     * @param hints  reflection registrations for the application
     * @param method annotated task handler
     */
    @Override
    protected void registerMethodHint(final ReflectionHints hints, final Method method) {
        super.registerMethodHint(hints, method);
        binding.registerReflectionHints(hints, method.getGenericParameterTypes());
    }
}
