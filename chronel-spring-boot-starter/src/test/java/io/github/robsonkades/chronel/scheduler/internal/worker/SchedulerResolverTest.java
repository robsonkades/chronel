package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.concurrent.ScheduledThreadPoolExecutor;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Scheduler resolution")
class SchedulerResolverTest {
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    private final SchedulerResolver resolver = new SchedulerResolver(beans);

    @DisplayName("Uses virtual threads when no scheduler is available")
    @Test
    void noSchedulerUsesVirtualThreads() {
        assertThat(resolver.resolve("")).isNull();
        assertThat(resolver.nameOf(null)).isEqualTo("virtual");
    }

    @DisplayName("Fails when the explicitly named scheduler is missing")
    @Test
    void missingExplicitBeanFailsInsteadOfFallingBack() {
        final var only = new ThreadPoolTaskScheduler();
        beans.registerSingleton("custom", only);
        assertThat(resolver.resolve("")).isSameAs(only);
        assertThatThrownBy(() -> resolver.resolve("missing"))
                .isInstanceOf(NoSuchBeanDefinitionException.class)
                .hasMessageContaining("missing");
    }

    @DisplayName("Prefers the primary bean over the conventionally named scheduler")
    @Test
    void primaryWinsOverTheConventionalName() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("taskScheduler", ThreadPoolTaskScheduler.class);
            context.registerBean("chosen", ThreadPoolTaskScheduler.class, bean -> bean.setPrimary(true));
            context.refresh();
            final var lookup = new SchedulerResolver(context.getBeanFactory());
            assertThat(lookup.resolve("")).isSameAs(context.getBean("chosen"));
            assertThat(lookup.resolve("taskScheduler")).isSameAs(context.getBean("taskScheduler"));
        }
    }

    @DisplayName("Resolves a native executor by name and uses it by default when no Spring scheduler exists")
    @Test
    void serviceIsEligibleByNameAndAsDefaultWhenNoSpringSchedulerExists() {
        try (var executor = new ScheduledThreadPoolExecutor(1)) {
            beans.registerSingleton("nativePool", executor);
            assertThat(resolver.resolve("")).isSameAs(executor);
            assertThat(resolver.resolve("nativePool")).isSameAs(executor);
            final var spring = new ThreadPoolTaskScheduler();
            beans.registerSingleton("springPool", spring);
            assertThat(resolver.resolve("")).isSameAs(spring);
            assertThat(resolver.resolve("nativePool")).isSameAs(executor);
        }
    }
}
