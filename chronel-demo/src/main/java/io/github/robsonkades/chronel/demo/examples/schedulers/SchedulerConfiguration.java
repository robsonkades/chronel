package io.github.robsonkades.chronel.demo.examples.schedulers;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Demonstrates default scheduler resolution, explicit selection and native executors. Only the {@code boot} profile
 * enables Spring scheduling infrastructure.
 */
@Configuration(proxyBeanMethods = false)
class SchedulerConfiguration {
    /**
     * Provides the scheduler beans selected by the active profiles.
     */
    SchedulerConfiguration() {
    }

    /**
     * Provides the conventionally named default in the {@code pools} profile.
     *
     * @return a four-thread pool with the {@code DEFAULT-} prefix
     */
    @Bean
    @Profile("pools")
    ThreadPoolTaskScheduler taskScheduler() {
        return pool("DEFAULT-", 4);
    }

    /**
     * Makes the same executor available as {@code scheduledExecutor} and through the {@code finance} qualifier.
     *
     * @return a two-thread pool with the {@code SCHED-} prefix
     */
    @Bean("scheduledExecutor")
    @Qualifier("finance")
    @Profile({"pools", "single"})
    ThreadPoolTaskScheduler scheduledExecutor() {
        return pool("SCHED-", 2);
    }

    /**
     * Overrides default selection in the {@code primary} profile while preserving explicit scheduler choices.
     *
     * @return the preferred two-thread scheduler
     */
    @Bean
    @Primary
    @Profile("primary")
    ThreadPoolTaskScheduler primaryScheduler() {
        return pool("PRIMARY-", 2);
    }

    /**
     * Demonstrates resolution of a JDK executor in the {@code native} profile.
     *
     * @return a two-thread scheduled executor with the {@code NATIVE-} prefix
     */
    @Bean
    @Profile("native")
    ScheduledExecutorService nativeExecutor() {
        return new ScheduledThreadPoolExecutor(2, Thread.ofPlatform().name("NATIVE-", 1).factory());
    }

    /**
     * Activates Spring Boot's scheduler in the {@code boot} profile.
     */
    @Configuration(proxyBeanMethods = false)
    @Profile("boot")
    @EnableScheduling
    static class BootScheduling {
        /**
         * Enables the profile that delegates scheduler creation to Spring Boot.
         */
        BootScheduling() {
        }
    }

    /**
     * Configures a bounded pool that waits for running work on shutdown.
     *
     * @param prefix thread name prefix
     * @param size   number of worker threads
     * @return the configured Spring scheduler
     */
    private static ThreadPoolTaskScheduler pool(final String prefix, final int size) {
        final var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(size);
        scheduler.setThreadNamePrefix(prefix);
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(5);
        return scheduler;
    }
}
