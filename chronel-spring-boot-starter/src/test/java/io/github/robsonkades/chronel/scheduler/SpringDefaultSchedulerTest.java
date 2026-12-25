package io.github.robsonkades.chronel.scheduler;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import example.HostApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        classes = {HostApplication.class, SpringDefaultSchedulerTest.ScheduledJobs.class},
        properties = {
                "chronel.worker-enabled=true",
                "spring.task.scheduling.thread-name-prefix=boot-scheduler-",
                "spring.task.scheduling.pool.size=2"
        }
)
@DisplayName("Spring Boot default scheduler")
class SpringDefaultSchedulerTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableScheduling
    static class ScheduledJobs {
        final LinkedBlockingQueue<String> threads = new LinkedBlockingQueue<>();

        @ChronelTask("probe")
        public void probe(final String value) {
            threads.add(Thread.currentThread().getName());
        }
    }

    @DisplayName("Routes unqualified handlers to the Spring Boot scheduler")
    @Test
    void unqualifiedHandlerUsesTheBootScheduler(@Autowired final ChronelScheduler scheduler, @Autowired final ScheduledJobs jobs) throws InterruptedException {
        scheduler.enqueue("example");
        assertThat(jobs.threads.poll(5, TimeUnit.SECONDS)).startsWith("boot-scheduler-");
    }
}
