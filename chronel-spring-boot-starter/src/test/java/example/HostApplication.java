package example;

import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import org.jspecify.annotations.NullMarked;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.Task;

@NullMarked
@SpringBootApplication
public class HostApplication {
    public record Invoice(long number) {
    }

    @Bean
    public BlockingQueue<Invoice> deliveries() {
        return new LinkedBlockingQueue<>();
    }

    @Bean
    public Task.OneTime<Invoice> invoice(final BlockingQueue<Invoice> deliveries) {
        return new Task.OneTime<>("invoice", Invoice.class, deliveries::add);
    }

    @Bean
    Task.Recurring daily() {
        return new Task.Recurring(
                "daily", Schedule.fixedDelay(Duration.ofDays(1)), () -> {
        }
        );
    }
}
