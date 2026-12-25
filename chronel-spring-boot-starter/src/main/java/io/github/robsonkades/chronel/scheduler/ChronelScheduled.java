package io.github.robsonkades.chronel.scheduler;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.aot.hint.annotation.Reflective;

/**
 * Registers one persistent recurrence for a synchronous, no-argument {@code void}
 * method on a Spring singleton. Specify exactly one of {@link #cron()},
 * {@link #fixedDelay()} or {@link #fixedRate()}. Attribute values support
 * Spring property placeholders resolved at startup.
 *
 * <p>Use an eager singleton and a method callable through the Spring bean.
 * Asynchronous methods, static or private methods and final methods on
 * class-based proxies are rejected. The annotation creates a definition during
 * discovery. A worker creates the row at startup only if it is missing.
 *
 * <p>Changing the rule leaves an existing due time and pause state intact.
 * The next calculation uses the rule registered on the worker that advances
 * the occurrence. Keep it consistent across nodes. Give the method an explicit
 * name if renaming the class or method should preserve its stored identity.
 * <p>
 * {@snippet :
 * @ChronelScheduled(name = "month-end", cron = "0 0 9 L * ?", zone = "America/Sao_Paulo")
 * public void closeMonth() {
 *     ledger.closeMonth();
 * }
 *}
 *
 * @see Task.Recurring
 * @see ChronelScheduler#scheduleRecurring(Object, Schedule)
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Reflective
public @interface ChronelScheduled {
    /**
     * Sets the definition name. The stored instance uses ID {@code recurring}.
     *
     * @return the explicit name or an empty string to derive {@code SimpleClassName.methodName}
     */
    String name() default "";

    /**
     * Matches calendar times in the configured {@linkplain #zone() zone}.
     *
     * @return a seconds-first cron expression or macro, empty when unused
     * @see Schedule#cron(String, java.time.ZoneId)
     */
    String cron() default "";

    /**
     * Selects the time zone for cron expressions.
     *
     * @return a {@link java.time.ZoneId} identifier, defaulting to UTC
     */
    String zone() default "UTC";

    /**
     * Waits after each completed occurrence before scheduling the next.
     *
     * @return a duration of at least one millisecond, such as {@code 5s}, or empty when unused
     * @see Schedule#fixedDelay(java.time.Duration)
     */
    String fixedDelay() default "";

    /**
     * Keeps the original cadence and skips elapsed slots.
     *
     * @return a duration of at least one millisecond, such as {@code PT1M}, or empty when unused
     * @see Schedule#fixedRate(java.time.Duration)
     */
    String fixedRate() default "";

    /**
     * Selects a Spring {@link org.springframework.scheduling.TaskScheduler} or
     * {@link java.util.concurrent.ScheduledExecutorService} by bean name or qualifier.
     * With an empty value, Chronel uses the Spring default when available and falls
     * back to virtual threads otherwise.
     *
     * @return scheduler selector, empty by default
     */
    String scheduler() default "";
}
