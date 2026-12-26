package io.github.robsonkades.chronel.scheduler;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.aot.hint.annotation.Reflective;

import io.github.robsonkades.chronel.scheduler.internal.registry.TaskReflectiveProcessor;

/**
 * Registers a synchronous payload handler on a Spring singleton. The method must be
 * invocable through the bean, return {@code void} and take one concrete reference type.
 * The method and its declaring bean must allow synchronous invocation without {@code @Async}.
 * String attributes support Spring property placeholders.
 *
 * <p>Declare the method on an eager singleton. Private or static methods,
 * final methods on class-based proxies and parameterized arguments such as
 * {@code List<Invoice>} are rejected. Wrap collections in a concrete DTO.
 * The method must be visible through the Spring proxy for advice such as
 * {@code @Transactional} to apply.
 *
 * <p>Choose a stable name unique across all task beans and annotated methods.
 * The worker uses this name to find the input class for stored JSON. The
 * Spring AOT processor registers the method and its payload for reflection
 * in native images. For programmatic {@link Task.OneTime} beans, register
 * the input class with {@link org.springframework.aot.hint.annotation.RegisterReflectionForBinding}.
 *
 * <p>The following example assumes a scheduler bean named or qualified {@code billing}.
 * <p>
 * {@snippet :
 * @ChronelTask(value = "send-invoice", scheduler = "billing")
 * public void send(Invoice invoice) {
 *     mailer.send(invoice);
 * }
 *}
 *
 * @see ChronelScheduler#enqueue(Object)
 * @see ChronelScheduler#scheduleRecurring(Object, Schedule)
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Reflective(TaskReflectiveProcessor.class)
public @interface ChronelTask {
    /**
     * Names the handler used to decode and execute stored payloads.
     *
     * @return a unique definition name following the {@link TaskKey} rules
     */
    String value();

    /**
     * Selects a Spring {@link org.springframework.scheduling.TaskScheduler} or
     * {@link java.util.concurrent.ScheduledExecutorService} by bean name or qualifier.
     * With an empty value, Chronel uses the Spring default when available and falls
     * back to virtual threads otherwise.
     *
     * @return scheduler selector, empty by default
     */
    String scheduler() default "";

    /**
     * Caps concurrent attempts for this task name across workers sharing the
     * same Spring task registry. One-time and recurring submissions share the
     * limit. Each attempt holds its slot through database completion. Worker
     * and scheduler limits still apply. Separate contexts have independent limits.
     *
     * @return a positive limit, or zero for no additional limit
     */
    int maxConcurrency() default 0;
}
