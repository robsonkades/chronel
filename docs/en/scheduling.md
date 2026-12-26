# Schedule tasks in Spring Boot

[Documentation](README.md) · [Português (Brasil)](../pt-BR/scheduling.md)

[Install the queue](installation.md) first. The examples below illustrate separate application configurations. Supply
your own domain types and services.

## Register annotated methods

See [an annotated task](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/enqueue/InvoiceDelivery.java)
and [a cron schedule](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/cron/InvoiceReconciliation.java)
in the demo.
The handler can open a Spring transaction after the acquisition commits.

```java
import io.github.robsonkades.chronel.scheduler.ChronelScheduled;
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class InvoiceJobs {
    record SendInvoice(long number) {
    }

    private final InvoiceService service;

    InvoiceJobs(InvoiceService service) {
        this.service = service;
    }

    @Transactional
    @ChronelTask("send-invoice")
    public void send(SendInvoice request) {
        service.send(request.number());
    }

    @ChronelScheduled(name = "reconcile", cron = "0 0 9 L * ?", zone = "America/Sao_Paulo")
    public void reconcile() {
        service.reconcile();
    }
}
```

Inject `ChronelScheduler` and use `scheduler.enqueue(request)` for immediate delivery,
`scheduler.schedule(request, when)` for a future instant or
`scheduler.schedule(request, "order-42", when)` for an explicit key.
The first two forms generate a UUIDv7. Type-based submission requires exactly one
registered task for the request's concrete runtime class. Use the scheduler after
task discovery, for example in an `ApplicationRunner`. Calls made during bean
construction can fail because the registry is still being populated.

Define handlers on eagerly initialized singletons. Methods must be invocable through
the Spring bean, synchronous, non-static and return void. Avoid private, final and
`@Async` methods. A `@ChronelTask` method takes one concrete input. A `@ChronelScheduled`
method takes no arguments. Choose one of `cron`, `fixedDelay = "30s"` or `fixedRate = "1m"`.
Placeholders such as `${jobs.interval}` are resolved at startup. Cron defaults to UTC.
An omitted recurring name defaults to `ClassName.methodName`. Explicit names remain
stable across refactoring.

## Limit concurrency per task

Set `maxConcurrency` on `@ChronelTask` to cap concurrent attempts for a task name on each application instance.
The limit works with virtual threads and Spring schedulers, including shared pools.

```java
@ChronelTask(value = "data-extraction", maxConcurrency = 5)
public void extract(ExtractionRequest request) {
    extractionService.extract(request);
}
```

With `chronel.workers=8` and enough scheduler capacity, up to five extractions can hold slots at once.
While all five slots are busy, further extractions stay available in the database and the worker can pick up other
task types. A slot is released after database completion, including on failure. One-time and recurring submissions
under the same name share the limit.

The starter creates one `TaskWorker` per Spring context. If you create four workers sharing the same `TaskRegistry`,
they can run up to five extractions combined. The `chronel.workers` setting controls each worker's capacity.
Two contexts with independent registries can run up to ten extractions in total.

The default `0` leaves only the worker and scheduler limits in effect. Negative values fail startup.
With one worker, raise `chronel.workers` from the default of `4` to at least `5` to reach five concurrent attempts.
Each task with a positive limit gets a separate acquisition query when capacity is available.
No schema change is required.

## Choose a Spring scheduler

Both `@ChronelScheduled` and `@ChronelTask` accept `scheduler`. Use a Spring bean name,
a qualifier or a property placeholder. The choice applies to every instance of
the handler, including typed recurrences.

```java
@Configuration(proxyBeanMethods = false)
class Pools {
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var pool = new ThreadPoolTaskScheduler();
        pool.setPoolSize(4);
        pool.setThreadNamePrefix("default-");
        return pool;
    }

    @Bean
    ThreadPoolTaskScheduler scheduledExecutor() {
        var pool = new ThreadPoolTaskScheduler();
        pool.setPoolSize(2);
        pool.setThreadNamePrefix("SCHED-");
        return pool;
    }
}

@Component
class Jobs {
    @ChronelScheduled(fixedDelay = "5m")
    public void reconcile() {
        // Runs on taskScheduler.
    }

    @ChronelScheduled(scheduler = "scheduledExecutor", fixedRate = "1h")
    public void report() {
        // Shares the two SCHED- threads with invoice delivery.
    }

    @ChronelTask(value = "invoice", scheduler = "${jobs.invoice.pool:scheduledExecutor}")
    public void send(InvoicePayload input) {
        // Runs on the configured pool.
    }
}
```

Spring initializes and destroys the beans. An explicit name must resolve to a
`TaskScheduler` or `ScheduledExecutorService` when the worker starts. An unknown
or ambiguous qualifier fails startup. With no qualifier, Chronel looks for a
unique or primary `TaskScheduler`, then the conventional name `taskScheduler`
if several beans match. It also supports a default `ScheduledExecutorService`.
If there is no resolvable default, Chronel runs the handler on its own virtual
thread. Programmatic task beans use the same default.

**A single custom scheduler also becomes the default.** Applications already
using Spring scheduling may therefore change handler concurrency on upgrade.
Spring Boot's auto-configured scheduler is eligible when present. Chronel does
not require `@EnableScheduling`. The starter never changes the host pool or
creates a second Spring trigger for a recurring method.

The poller rotates through groups of tasks with free capacity. All pools on a worker
share its `chronel.workers` limit. For a `ThreadPoolTaskScheduler`
backed by a `ScheduledThreadPoolExecutor` or a directly registered
`ScheduledThreadPoolExecutor`, Chronel also caps its in-flight claims at the
pool's core size. Other executors may hide their capacity. Unrelated users
of a shared pool can delay dispatch. Keep the default throwing rejection
policy. Rejected submissions and tasks still queued after one heartbeat
interval are released without spending a retry. A handler exception uses
the normal retry policy. Polling, heartbeat, recovery and completion run
outside the application pools. No schema change is needed for routing.

## Schedule recurring work per customer

Use one typed handler for both single deliveries and recurring work. For example,
given a registered `@ChronelTask("invoice")` method taking `InvoicePayload(long customerId)`,
submit a separate schedule for each customer.

```java
TaskKey first = scheduler.scheduleRecurring(
        new InvoicePayload(123L),
        Schedule.cron("0 0 9 * * ?", ZoneId.of("America/Sao_Paulo"))
);
TaskKey second = scheduler.scheduleRecurring(
        new InvoicePayload(456L),
        Schedule.fixedRate(Duration.ofMinutes(5))
);

scheduler.pause(first);  // Customer 456 keeps running.
scheduler.resume(first);
```

Each call creates a new UUIDv7, even for identical inputs. Keep the returned
`TaskKey` to control that instance. The JSON payload and its schedule share one
`chronel_task` row and survive restarts. The first execution uses the next cron
match or one full interval after submission. Fixed rate keeps the nominal
anchor and skips missed slots. Use `Schedule.fixedDelay(Duration.ofMinutes(5))`
to wait five minutes from completion instead. A failed attempt retries the same
payload before the instance advances to its next occurrence.

For multiple handlers with the same input type, pass the registered
`Task.OneTime<T>` bean explicitly as `scheduler.scheduleRecurring(task, input, schedule)`.
Only schedules created by `Schedule.cron`, `Schedule.fixedRate` and `Schedule.fixedDelay`
can be persisted. Custom schedule lambdas remain available on `Task.Recurring` beans.

## Register beans programmatically

Use this alternative for explicit typed references or multiple handlers per input class.
Supply a reference type to `Task.OneTime`. Use `Integer.class` for integer payloads.
Primitive class tokens such as `int.class` fail at construction.
Register a task name only once across both styles. The name identifies the same handler and
input type across deployments. Use a new name for an incompatible change.

```java
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.Task;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
class InvoiceTasks {
    record Invoice(long number) {
    }

    @Bean
    Task.OneTime<Invoice> sendInvoice(InvoiceService service) {
        return new Task.OneTime<>("send-invoice", Invoice.class, service::send);
    }

    @Bean
    Task.Recurring reconcile(InvoiceService service) {
        ZoneId zone = ZoneId.of("America/Sao_Paulo");
        Schedule schedule = Schedule.cron("0 0 9 L * ?", zone);
        return new Task.Recurring("reconcile", schedule, service::reconcile);
    }
}
```

Inject `ChronelScheduler` and the registered `Task.OneTime<Invoice>` bean. Call
`scheduler.schedule(sendInvoice, "order-42", invoice, when)` with an `Instant`.
An optional fifth argument sets priority. Earlier eligibility wins, then higher priority.
The returned `TaskKey` works with `pause` and `resume`. Only `Task.Recurring`
and `@ChronelScheduled` use the fixed ID `recurring`. A pause prevents new acquisitions and lets an active attempt
finish.

See [execution and shutdown](execution.md) for retries and recovery.
