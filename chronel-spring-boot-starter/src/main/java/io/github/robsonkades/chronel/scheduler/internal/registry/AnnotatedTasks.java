package io.github.robsonkades.chronel.scheduler.internal.registry;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Async;
import org.springframework.util.ReflectionUtils;

import io.github.robsonkades.chronel.scheduler.ChronelScheduled;
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.Task;
import io.github.robsonkades.chronel.scheduler.exception.InvalidScheduleException;
import io.github.robsonkades.chronel.scheduler.exception.InvalidTaskDefinitionException;

/**
 * Inspect the target type but invoke the managed proxy so transaction advice still runs.
 */
final class AnnotatedTasks {

    /**
     * Finds either Chronel annotation before checking the handler signature.
     */
    private static final ReflectionUtils.MethodFilter HANDLER = method -> method.isAnnotationPresent(ChronelTask.class) || method.isAnnotationPresent(
            ChronelScheduled.class);

    /**
     * Resolves placeholders at discovery time.
     */
    private final Environment environment;

    /**
     * Creates a scanner for singleton instances already available in the application.
     *
     * @param environment source of application properties and placeholders
     */
    AnnotatedTasks(final Environment environment) {
        this.environment = environment;
    }

    /**
     * Selects a method callable through the managed proxy so that advice is preserved.
     *
     * @param bean   managed instance or its Spring proxy
     * @param method annotated method on the target class
     * @return the accessible invocation target
     * @throws InvalidTaskDefinitionException if asynchronous execution or method modifiers violate the handler contract
     */
    private static Method invocableMethod(final Object bean, final Method method) {
        if (AnnotatedElementUtils.hasAnnotation(
                method,
                Async.class
        ) || AnnotatedElementUtils.hasAnnotation(AopUtils.getTargetClass(bean), Async.class)) {
            throw new InvalidTaskDefinitionException("Chronel requires a synchronous handler, remove @Async from " + method);
        }
        final var modifiers = method.getModifiers();
        if (Modifier.isFinal(modifiers) && AopUtils.isCglibProxy(bean)) {
            throw new InvalidTaskDefinitionException("Cannot invoke a final method through a class proxy: " + method);
        }
        if (Modifier.isStatic(modifiers) || Modifier.isPrivate(modifiers) || method.getReturnType() != void.class) {
            throw new InvalidTaskDefinitionException("Expected an invocable void instance method: " + method);
        }
        final var target = AopUtils.selectInvocableMethod(method, bean.getClass());
        ReflectionUtils.makeAccessible(target);
        return target;
    }

    /**
     * Checks that the handler takes one concrete, nonprimitive class.
     *
     * @param method annotated method on the target class
     * @return the exact type used for dispatch and JSON binding
     * @throws InvalidTaskDefinitionException if the method does not declare a supported input
     */
    private static Class<?> inputType(final Method method) {
        if (method.getParameterCount() != 1 || !(method.getGenericParameterTypes()[0] instanceof Class<?> input) || input.isPrimitive() || input.isInterface() || Modifier.isAbstract(
                input.getModifiers())) {
            throw new InvalidTaskDefinitionException("Expected one concrete reference type on " + method);
        }
        return input;
    }

    /**
     * Scans target methods and associates execution settings with their task names.
     *
     * @param beans  application bean factory
     * @param routes destination for explicit routing and concurrency settings
     * @return definitions backed by managed singleton instances
     */
    List<Task> discover(final ConfigurableListableBeanFactory beans, final Map<String, TaskRegistry.Route> routes) {
        final var definitions = new ArrayList<Task>();
        for (final var name : beans.getSingletonNames()) {
            final var bean = beans.getSingleton(name);
            if (bean == null) {
                continue;
            }
            final Class<?> type = AopUtils.getTargetClass(bean);
            for (final var method : MethodIntrospector.selectMethods(type, HANDLER)) {
                final var task = definition(bean, method);
                definitions.add(task);
                final var typed = method.getAnnotation(ChronelTask.class);
                final var qualifier = resolve(typed != null ? typed.scheduler() : method
                        .getAnnotation(ChronelScheduled.class)
                        .scheduler());
                final var limit = typed == null ? 0 : typed.maxConcurrency();
                if (!qualifier.isEmpty() || limit != 0) {
                    routes.put(task.name(), new TaskRegistry.Route(qualifier, limit));
                }
            }
        }
        return definitions;
    }

    /**
     * Converts one annotated method into a synchronous task definition.
     *
     * @param bean   managed instance or its Spring proxy
     * @param method annotated method on the target class
     * @return the typed or recurring definition
     * @throws InvalidTaskDefinitionException for conflicting annotations or incompatible handler signatures
     * @throws InvalidScheduleException       if the recurrence is invalid
     */
    Task definition(final Object bean, final Method method) {
        final var typed = method.getAnnotation(ChronelTask.class);
        final var recurring = method.getAnnotation(ChronelScheduled.class);
        if ((typed == null) == (recurring == null)) {
            throw new InvalidTaskDefinitionException("Expected exactly one Chronel annotation on " + method);
        }
        final var target = invocableMethod(bean, method);
        if (typed != null) {
            if (typed.maxConcurrency() < 0) {
                throw new InvalidTaskDefinitionException("maxConcurrency must be non-negative on " + method);
            }
            return new Task.OneTime<>(
                    resolve(typed.value()),
                    inputType(method),
                    value -> ReflectionUtils.invokeMethod(target, bean, value)
            );
        }
        if (method.getParameterCount() != 0) {
            throw new InvalidTaskDefinitionException("Expected a no-argument recurring method: " + method);
        }
        final var configuredName = resolve(recurring.name());
        final var name = configuredName.isBlank() ? method
                .getDeclaringClass()
                .getSimpleName() + "." + method.getName() : configuredName;
        return new Task.Recurring(name, schedule(recurring, method), () -> ReflectionUtils.invokeMethod(target, bean));
    }

    /**
     * Resolves the three timing attributes before validating mutual exclusion.
     *
     * @param annotation recurring handler metadata
     * @param method     annotated method on the target class
     * @return the configured recurrence
     * @throws InvalidScheduleException if the timing rule is missing, ambiguous or invalid
     */
    private Schedule schedule(final ChronelScheduled annotation, final Method method) {
        final var cron = resolve(annotation.cron());
        final var delay = resolve(annotation.fixedDelay());
        final var rate = resolve(annotation.fixedRate());
        final var count = Stream.of(cron, delay, rate).filter(value -> !value.isBlank()).count();
        if (count != 1) {
            throw new InvalidScheduleException("Choose exactly one of cron, fixedDelay or fixedRate on " + method);
        }
        if (!cron.isBlank()) {
            final var zone = resolve(annotation.zone());
            try {
                return Schedule.cron(cron, ZoneId.of(zone));
            } catch (final DateTimeException cause) {
                throw new InvalidScheduleException("Invalid time zone on " + method, cause);
            }
        }
        final Duration interval;
        try {
            interval = DurationStyle.detectAndParse(delay.isBlank() ? rate : delay);
        } catch (final IllegalArgumentException cause) {
            throw new InvalidScheduleException("Invalid interval on " + method, cause);
        }
        return delay.isBlank() ? Schedule.fixedRate(interval) : Schedule.fixedDelay(interval);
    }

    /**
     * Expands required Spring placeholders and trims surrounding whitespace.
     *
     * @param expression raw annotation value
     * @return the resolved attribute
     */
    private String resolve(final String expression) {
        return environment.resolveRequiredPlaceholders(expression).trim();
    }
}
