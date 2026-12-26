# Schedule invoices and control reminders

[Documentation](README.md) · [Português (Brasil)](../pt-BR/recipes.md)

Use these examples in a Spring Boot application with the [starter and queue installed](installation.md). Put both
classes in the same package under your application's component scan. Add your package declaration above each import
block. The handler prints a message so you can test scheduling without contacting customers.

## Register one handler

Save as `InvoiceJobs.java`. Register only one task for the `Invoice` type when using type-based submission.

```java
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import org.springframework.stereotype.Component;

@Component
public class InvoiceJobs {
    public record Invoice(long number) {}

    @ChronelTask("invoice.send.v1")
    public void send(Invoice invoice) {
        System.out.println("Processing invoice " + invoice.number());
    }
}
```

## Offer immediate, delayed and recurring delivery

Save as `InvoiceService.java`. Immediate requests receive generated IDs. Delayed requests use a predictable ID. The
recurring example uses a six-field cron expression with seconds first and an explicit time zone.

```java
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import java.time.Instant;
import java.time.ZoneId;
import org.springframework.stereotype.Service;

@Service
public class InvoiceService {
    private final ChronelScheduler scheduler;

    public InvoiceService(ChronelScheduler scheduler) {
        this.scheduler = scheduler;
    }

    public TaskKey sendNow(long number) {
        return scheduler.enqueue(new InvoiceJobs.Invoice(number));
    }

    public TaskKey sendLater(long number, Instant due) {
        return scheduler.schedule(
                new InvoiceJobs.Invoice(number), "invoice-" + number, due);
    }

    public TaskKey remindDaily(long number) {
        var rule = Schedule.cron("0 0 9 * * ?", ZoneId.of("America/Sao_Paulo"));
        return scheduler.scheduleRecurring(new InvoiceJobs.Invoice(number), rule);
    }

    public boolean pause(TaskKey key) {
        return scheduler.pause(key);
    }

    public boolean resume(TaskKey key) {
        return scheduler.resume(key);
    }
}
```

## Check each schedule

After startup, call these methods from an application service or integration test with the injected
`InvoiceService service`. Import `TaskKey` and `Instant` as above.

```java
TaskKey now = service.sendNow(41);
TaskKey later = service.sendLater(42, Instant.now().plusSeconds(30));
TaskKey reminder = service.remindDaily(43);
boolean paused = service.pause(reminder);
```

- **Invoice 41** becomes eligible after commit. Look for `Processing invoice 41` in the console.
- **Invoice 42** cannot start before the requested time. Until successful completion, its ID is `invoice-42`. A second
  submission with this key while the row exists can roll back the transaction.
- **Invoice 43** has an independent schedule for 09:00 in São Paulo. The example pauses that schedule. Keep the returned
  key with the authorized customer's subscription. Call `service.resume(reminder)` later to resume it. A past due time
  may run immediately.

Use each creation call once per intended operation. Repeating `remindDaily` creates another reminder. To create a single
reminder across replicas, enforce a unique subscription in your own database and save the key in the same transaction as
submission.

For a fixed interval after completion, replace the cron rule with
`Schedule.fixedDelay(java.time.Duration.ofMinutes(5))`. For a fixed cadence that skips missed slots, use
`Schedule.fixedRate(java.time.Duration.ofMinutes(5))`. See [scheduling](scheduling.md)
and [safe retries](best-practices.md) before replacing the console output with a real side effect.
