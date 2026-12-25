package io.github.robsonkades.chronel.demo;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Scheduler selection by application profile")
class DemoProfilesTest {
    @DisplayName("Resolves an explicit pool by name, qualifier, or property")
    @ParameterizedTest(name = "{0} routes unqualified tasks to {1}")
    @CsvSource({
            "pools,   DEFAULT-",
            "primary, PRIMARY-",
            "single,  SCHED-"
    })
    void explicitPoolWorksByNameQualifierAndPlaceholder(final String profile, final String defaultPool, final CapturedOutput output) {
        try (var app = start("--spring.profiles.active=" + profile)) {
            triggerRecurringJobs(app);
            await().untilAsserted(() -> {
                assertInvoiceThreads(output.getOut(), defaultPool, "SCHED-");
                assertReportThreads(output.getOut());
            });
        }
    }

    @DisplayName("Routes only customer invoices to the overridden scheduler")
    @Test
    void propertyOverrideMovesOnlyTheCustomerInvoices(final CapturedOutput output) {
        try (var app = start("--demo.invoice.scheduler=taskScheduler")) {
            assertThat(app.getEnvironment().matchesProfiles("pools")).isTrue();
            triggerRecurringJobs(app);
            await().untilAsserted(() -> {
                assertInvoiceThreads(output.getOut(), "DEFAULT-", "DEFAULT-");
                assertReportThreads(output.getOut());
            });
        }
    }

    @DisplayName("Routes all invoices to the shared scheduler")
    @ParameterizedTest(name = "{0} routes all tasks to {1}")
    @CsvSource({"boot, BOOT-", "native, NATIVE-"})
    void sharedSchedulerHandlesAllInvoices(final String profile, final String prefix, final CapturedOutput output) {
        try (var app = start("--spring.profiles.active=" + profile)) {
            triggerRecurringJobs(app);
            await().untilAsserted(() -> assertInvoiceThreads(output.getOut(), prefix, prefix));
        }
    }

    @DisplayName("Uses virtual threads when no default scheduler exists")
    @Test
    void missingDefaultUsesVirtualThreads(final CapturedOutput output) {
        try (var app = start("--spring.profiles.active=virtual")) {
            triggerRecurringJobs(app);
            await().untilAsserted(() -> {
                assertInvoiceThreads(output.getOut(), "chronel-task-", "chronel-task-");
                assertThat(output.getOut()).contains("virtual=true");
            });
        }
    }

    @DisplayName("Runs a rejected task again without consuming a retry")
    @Test
    void rejectedTaskRunsAgainWithoutSpendingARetry(final CapturedOutput output) {
        try (var app = start("--spring.profiles.active=reject")) {
            triggerRecurringJobs(app);
            await().untilAsserted(() -> {
                assertThat(output.getOut()).contains("Scheduler rejected");
                assertInvoiceThreads(output.getOut(), "RETRY-", "RETRY-");
            });
            final var jdbc = app.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("select count(*) from chronel_task where last_failure is not null",
                    Integer.class)).isZero();
        }
    }

    @DisplayName("Dispatches express shipping first when both orders have the same due time")
    @Test
    void priorityBreaksTies(final CapturedOutput output) {
        try (var app = start("--spring.profiles.active=priority")) {
            await().untilAsserted(() -> assertThat(output.getOut()).containsSubsequence("Dispatched express", "Dispatched standard"));
        }
    }

    @DisplayName("Routes the same account type to two explicit beans and runs the recurring summary")
    @Test
    void explicitBeanSelection(final CapturedOutput output) {
        try (var app = start("--spring.profiles.active=beans")) {
            app.getBean(JdbcTemplate.class).update("""
                    update chronel_task set execution_time = ?
                    where task_name in ('payment-history', 'unpaid-count') and not picked
                    """, Instant.EPOCH);
            await().untilAsserted(() -> assertThat(output.getOut()).contains(
                    "Open invoices for 456 [1002]", "Paid invoices for 456 [1005]", "Unpaid invoices 2"
            ));
        }
    }

    @DisplayName("Stops the application after the final handler requests graceful shutdown")
    @Test
    void shutdownFromHandler(final CapturedOutput output) {
        try (var app = start("--spring.profiles.active=shutdown")) {
            await().until(() -> !app.isActive());
            assertThat(output.getOut()).contains("Payments received BRL 459.80");
        }
    }

    @DisplayName("Prevents startup when the configured scheduler is unknown")
    @Test
    void unknownSchedulerPreventsStartup() {
        assertThatThrownBy(() -> start("--spring.profiles.active=invalid").close())
                .hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class)
                .hasStackTraceContaining("missingScheduler");
    }

    private static void assertInvoiceThreads(final String logs, final String defaultPool, final String customerPool) {
        assertThat(logs).contains("Invoice demo-now | thread=" + defaultPool)
                .contains("Reconciliation completed | thread=" + defaultPool);
        for (final var customer : new long[]{123, 456, 789}) {
            assertThat(logs).contains("Recurring invoice for customer " + customer + " | thread=" + customerPool);
        }
    }

    private static void assertReportThreads(final String logs) {
        assertThat(logs).contains("Report completed | thread=SCHED-");
        for (int number = 1; number <= 4; number++) {
            assertThat(logs).contains("Export " + number + " completed | thread=SCHED-");
        }
    }

    private static void triggerRecurringJobs(final ConfigurableApplicationContext app) {
        // Bring the first execution forward without changing the registered schedules.
        app.getBean(JdbcTemplate.class).update("""
                update chronel_task set execution_time = ?
                where task_name in ('customer-invoice', 'reconcile', 'report') and not picked
                """, Instant.EPOCH);
    }

    private static ConfigurableApplicationContext start(final String option) {
        return new SpringApplicationBuilder(DemoApplication.class)
                .web(WebApplicationType.NONE)
                .run(
                        option,
                        "--spring.main.banner-mode=off",
                        "--spring.datasource.url=jdbc:h2:mem:" + UUID.randomUUID()
                );
    }
}
