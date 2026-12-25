package io.github.robsonkades.chronel.scheduler.internal.worker;

import java.util.concurrent.ScheduledExecutorService;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.annotation.BeanFactoryAnnotationUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.TaskSchedulerRouter;

/**
 * Resolves scheduler beans once at startup. The application retains ownership of those beans.
 *
 * @param beans application bean factory
 */
record SchedulerResolver(ConfigurableListableBeanFactory beans) {
    /**
     * Tries a Spring scheduler before a scheduled executor. Explicit qualifiers must resolve.
     *
     * @param qualifier bean name or qualifier, empty for default resolution
     * @return the selected bean or {@code null} for the unqualified virtual-thread fallback
     * @throws org.springframework.beans.factory.NoSuchBeanDefinitionException if an explicit selection is absent
     *                                                                         or ambiguous
     */
    @Nullable Object resolve(final String qualifier) {
        if (qualifier.isEmpty()) {
            final var scheduler = defaultBean(TaskScheduler.class);
            return scheduler != null ? scheduler : defaultBean(ScheduledExecutorService.class);
        }
        try {
            return BeanFactoryAnnotationUtils.qualifiedBeanOfType(beans, TaskScheduler.class, qualifier);
        } catch (final NoUniqueBeanDefinitionException ambiguous) {
            throw ambiguous;
        } catch (final NoSuchBeanDefinitionException absent) {
            return BeanFactoryAnnotationUtils.qualifiedBeanOfType(beans, ScheduledExecutorService.class, qualifier);
        }
    }

    /**
     * Chooses a metric label by looking for the resolved singleton by identity.
     *
     * @param scheduler resolved scheduler or {@code null} for direct execution
     * @return bean name, class name fallback or {@code virtual}
     */
    String nameOf(final @Nullable Object scheduler) {
        if (scheduler == null) {
            return "virtual";
        }
        final Class<?> type = scheduler instanceof TaskScheduler ? TaskScheduler.class : ScheduledExecutorService.class;
        for (final var name : beans.getBeanNamesForType(type, true, false)) {
            if (beans.getSingleton(name) == scheduler) {
                return name;
            }
        }
        return scheduler.getClass().getSimpleName();
    }

    /**
     * Uses the primary candidate or the conventional scheduler name if the type is ambiguous.
     *
     * @param <T>  requested bean type
     * @param type scheduler or executor contract
     * @return the default bean, or {@code null} if no default can be selected
     */
    private <T> @Nullable T defaultBean(final Class<T> type) {
        try {
            return beans.getBean(type);
        } catch (final NoUniqueBeanDefinitionException ambiguous) {
            final var name = TaskSchedulerRouter.DEFAULT_TASK_SCHEDULER_BEAN_NAME;
            if (beans.containsBean(name) && beans.isTypeMatch(name, type)) {
                return beans.getBean(name, type);
            }
            return null;
        } catch (final NoSuchBeanDefinitionException absent) {
            return null;
        }
    }
}
