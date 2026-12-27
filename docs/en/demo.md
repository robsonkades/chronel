# Chronel Demo

[Documentation](README.md) · [Português (Brasil)](../pt-BR/demo.md)

Run from the repository root with JDK 25 and PowerShell. These examples use port 8080.
If it is busy, add `--server.port=18080` to each Java command and update the URLs.

```powershell
.\mvnw.cmd verify
$jar = '.\chronel-demo\target\chronel-demo-0.1.0-SNAPSHOT.jar'
java -jar $jar
```

The default profile is `pools`. Look for `thread=DEFAULT-` and `thread=SCHED-` in the logs.
The default demo uses in-memory H2. Ctrl+C discards the schedules. Stop the application before trying another profile on the
same port.

## Local SQL Server

To keep the queue and sample data across restarts, follow the
[SQL Server setup](../../chronel-demo/README.md#run-with-local-sql-server). The `sqlserver` profile includes `pools`,
so you can run the same HTTP examples. Use a fresh demo database to repeat the initial payment and seat scenarios.

## Choose a Chronel feature

Open the package link to see the handler. The default profile is `pools`. Stop the application before switching
profiles.

| Package                                                                                                                               | API                               | Profile    | Example                                                                                          |
|---------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------|------------|--------------------------------------------------------------------------------------------------|
| [enqueue](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/enqueue/InvoiceDelivery.java)                  | `enqueue` + `@ChronelTask`        | `pools`    | Queue invoice 1001 and track delivery by `TaskKey`. A missing invoice rolls back the submission. |
| [schedule](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedule/SeatReservations.java)               | `schedule(input, id, when)`       | `pools`    | Release an unconfirmed seat after 30 seconds. The hold and task share a transaction.             |
| [recurring](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/recurring/CustomerStatements.java)           | `scheduleRecurring`               | `pools`    | Calculate customer balances with a fixed rate, a fixed delay and a zoned cron expression.        |
| [pauseresume](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/pauseresume/ScheduleControls.java)         | `pause` / `resume`                | `pools`    | Stop one customer's updates while other customers continue.                                      |
| [cron](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/cron/InvoiceReconciliation.java)                  | `@ChronelScheduled(cron)`         | `pools`    | Compare billed and paid amounts every second.                                                    |
| [fixedrate](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/fixedrate/ExportIndex.java)                  | `@ChronelScheduled(fixedRate)`    | `pools`    | Publish the list of available exports every ten seconds.                                         |
| [fixeddelay](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/fixeddelay/MailboxCleanup.java)             | `@ChronelScheduled(fixedDelay)`   | `pools`    | Remove deliveries older than one day, waiting a minute after each run.                           |
| [schedulers](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedulers/QuarterlyExports.java)           | `scheduler`                       | `pools`    | Run CSV exports on the pool qualified as `finance`.                                              |
| [taskbeans](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/taskbeans/AccountTasks.java)                 | `Task.OneTime` / `Task.Recurring` | `beans`    | Select two beans for the same input type and register a recurring summary.                       |
| [priority](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/priority/ShipmentPriority.java)               | `schedule(..., priority)`         | `priority` | Dispatch express before standard when the due times match.                                       |
| [retry](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/retry/PaymentReceipt.java)                       | `max-attempts` / `retry-delay`    | `retry`    | Observe retries and resume an exhausted receipt after payment.                                   |
| [rejection](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/rejection/RejectOnceScheduler.java)          | `RejectedExecutionException`      | `reject`   | Reject a submission before execution and release its claim without consuming a retry.            |
| [customschedule](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/customschedule/SettlementSchedule.java) | `Schedule.next`                   | `custom`   | Skip weekends and bank closures for a 9 AM settlement in São Paulo.                              |
| [shutdown](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/shutdown/EndOfDay.java)                       | `ChronelShutdown.request()`       | `shutdown` | Total payments and close the application from a handler.                                         |

## Read the example Javadoc

The package summaries explain how to run each example and what result to expect.
Generate the local reference from the repository root, including package-private handlers.

```powershell
.\mvnw.cmd -pl chronel-demo -am "-DdetectOfflineLinks=false" compile javadoc:javadoc-no-fork
```

On Linux or macOS, run `./mvnw -pl chronel-demo -am -DdetectOfflineLinks=false compile javadoc:javadoc-no-fork`.
Open `chronel-demo/target/reports/apidocs/index.html` in a browser.

[JobLog](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/support/JobLog.java) adds the
current thread name and virtual-thread flag to each example message.
Compare `thread=DEFAULT-` under `pools` with `virtual=true` under `virtual`.

## Try the default profile

Open [examples.http](../../chronel-demo/examples.http) in IntelliJ IDEA or run the PowerShell commands below in a second
terminal. Run each example separately against the default profile.
The [sample data](../../chronel-demo/src/main/resources/demo.sql) contains five invoices in Brazilian reais and three
seats. Restart the application to reset it. All deliveries and payments stay in H2.

```powershell
$base = 'http://127.0.0.1:8080'
```

### `enqueue` · Deliver an invoice

[InvoiceDelivery](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/enqueue/InvoiceDelivery.java)
queues the task and creates the local mailbox entry in one transaction. The request returns HTTP 202 with the task key.
Use its ID to read the delivery, even after the worker has removed the task from the queue.

```powershell
$key = Invoke-RestMethod -Method Post "$base/invoices/1001/send"
Invoke-RestMethod "$base/deliveries/$($key.id)"
```

Invoice 1001 belongs to customer 123 and totals BRL 120.00. Repeat the GET if `deliveredAt` is still empty. Replaying
the same task preserves the original timestamp. A new POST creates a separate delivery.

### `recurring` · Read a recurring statement

[CustomerStatements](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/recurring/CustomerStatements.java)
schedules the same calculation independently for each customer. Before the first calculation the endpoint returns
HTTP 204. After eight seconds, customer 456 has BRL 50.00 outstanding.

```powershell
Invoke-RestMethod "$base/jobs/customers/456/statement"
```

Use the [customer controls](#control-schedules-by-customer) to pause and resume a single statement.

### `cron` · Settle an outstanding balance

[InvoiceReconciliation](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/cron/InvoiceReconciliation.java)
checks for differences every second. Initially, invoice 1002 is partially paid and 1004 is unpaid.

```powershell
(Invoke-RestMethod "$base/reconciliation").differences
Invoke-RestMethod -Method Post "$base/invoices/1002/settle"
Start-Sleep -Seconds 2
(Invoke-RestMethod "$base/reconciliation").differences
```

Only invoice 1004 should remain. The next statement for customer 456 shows zero. The two scheduled tasks read the same
ledger on different schedules.

### `schedulers` · Download quarterly exports

[QuarterlyExports](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedulers/QuarterlyExports.java)
queues four CSV exports for 2025 on a two-thread pool. A separate task publishes the available quarters every ten
seconds. Use the `pools`, `primary` or `single` profile.

```powershell
Invoke-RestMethod "$base/exports"
(Invoke-WebRequest -UseBasicParsing "$base/exports/1.csv").Content
```

The first quarter contains only invoices 1001 and 1002. The CSV contains the original invoice amounts, independent of
payment status.

### `schedule` · Hold a seat for 30 seconds

[SeatReservations](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedule/SeatReservations.java)
stores the hold and schedules its expiration in one transaction. Confirm A2 before its deadline and leave A1
unconfirmed.

```powershell
Invoke-RestMethod -Method Post "$base/seats/A1/hold"
$hold = Invoke-RestMethod -Method Post "$base/seats/A2/hold"
Invoke-RestMethod -Method Post "$base/holds/$($hold.id)/confirm"
Invoke-RestMethod "$base/seats"
Start-Sleep -Seconds 32
Invoke-RestMethod "$base/seats"
```

Initially only A3 is available. A1 returns after the worker releases it. A second request for a held or confirmed seat
returns HTTP 409. Each expiration checks the hold ID and confirmation flag to protect later bookings.

## Try automatic retries and manual recovery

```powershell
java -jar $jar --spring.profiles.active=retry --server.address=127.0.0.1
```

Open [retry.http](../../chronel-demo/retry.http) in a second window. Invoice 1002 starts partially paid.
The receipt handler fails three times with a three-second delay between attempts. After the task pauses, settle invoice
1002 and resume it with the original key. Check that the fourth attempt populates `issuedAt`.
The `reject` profile demonstrates a separate case. The scheduler rejects the submission before the handler starts,
preserving the retry budget.

## Delay worker startup

To wait ten seconds before processing tasks on either pool, run the following command.

```powershell
java -jar $jar --chronel.startup-delay=10s
```

The default in `application.properties` is `0s`. The timer starts after recurring tasks have been registered.
The application accepts submissions and keeps their original due times during the delay.
When the delay ends, polling and recovery begin.

## Choose a scheduler

Replace `boot` with the profile you want to try.

```powershell
java -jar $jar --spring.profiles.active=boot
```

| Profile   | What to look for                                                                                                                                           |
|-----------|------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `pools`   | Reconciliation and one-time invoices use `taskScheduler` with the `DEFAULT-` prefix. Reports, exports and recurring statements share two `SCHED-` threads. |
| `single`  | The only bean, `scheduledExecutor`, also handles methods without an explicit scheduler. All use `SCHED-`.                                                  |
| `primary` | Also activates `pools`. The `@Primary` bean runs unqualified methods on `PRIMARY-`. Explicit selections keep using `SCHED-`.                               |
| `boot`    | `@EnableScheduling` activates Spring Boot auto-configuration. Both threads use `BOOT-`.                                                                    |
| `native`  | A `ScheduledExecutorService` handles named and default selections on `NATIVE-`.                                                                            |
| `virtual` | With no scheduler beans, handlers log `thread=chronel-task-...` and `virtual=true`.                                                                        |
| `reject`  | The pool deliberately rejects one submission. After `Scheduler rejected`, Chronel releases and reacquires the task. Look for `RETRY-`.                     |
| `invalid` | Startup fails on purpose because `missingScheduler` does not exist.                                                                                        |

Inspect
the [pool beans](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedulers/SchedulerConfiguration.java)
and [CSV export handler](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedulers/QuarterlyExports.java).
The export index uses the bean name `scheduledExecutor` and the exports use the qualifier `finance` for the same pool.

[Customer statements](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/recurring/CustomerStatements.java)
use `${demo.invoice.scheduler:}`.
To route them to `DEFAULT-` while keeping the report and exports on their original pool, run this command.

```powershell
java -jar $jar --demo.invoice.scheduler=taskScheduler
```

## Control schedules by customer

At
startup, [CustomerStatements](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/recurring/CustomerStatements.java)
creates three typed recurrences, each with its own UUIDv7.

| Customer | Schedule                                         |
|----------|--------------------------------------------------|
| 123      | Fixed rate of 5 seconds                          |
| 456      | Delay of 8 seconds after the previous completion |
| 789      | Cron every 15 seconds in `America/Sao_Paulo`     |

Open a second terminal. Each `GET /jobs` request
to [JobController](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedule/JobController.java)
schedules a new invoice for 30 seconds later. The second command after setting the URL lists the recurring keys.

```powershell
$url = 'http://localhost:8080/jobs'
Invoke-RestMethod -Uri $url
Invoke-RestMethod -Uri "$url/customers"
Invoke-RestMethod -Method Post -Uri "$url/customers/123/pause"
Start-Sleep -Seconds 16
Invoke-RestMethod -Method Post -Uri "$url/customers/123/resume"
```

Customers 456 and 789 continue while 123 is paused. An active attempt may finish.
Pause and resume return HTTP 204. An unknown customer returns HTTP 404.
[Profile tests](../../chronel-demo/src/test/java/io/github/robsonkades/chronel/demo/DemoProfilesTest.java) check thread
selection and rejection.
[HTTP tests](../../chronel-demo/src/test/java/io/github/robsonkades/chronel/demo/JobControllerTest.java) start the
application on a random local port and check the H2 schedules.

## Metrics

The demo includes Spring Boot Actuator and the Prometheus registry.
With `pools` active, use the second terminal to inspect the pools and export duration.

```powershell
$actuator = 'http://localhost:8080/actuator'
(Invoke-RestMethod "$actuator/metrics").names | Where-Object { $_ -like 'chronel.*' }
Invoke-RestMethod "$actuator/metrics/chronel.tasks.execution?tag=task:export&tag=outcome:success"
Invoke-RestMethod "$actuator/metrics/chronel.pool.capacity?tag=scheduler:scheduledExecutor"
(Invoke-WebRequest -UseBasicParsing "$actuator/prometheus").Content
```

`scheduledExecutor` has capacity 2. The `finance` qualifier selects the same bean.
All four exports share `task=export`. In the `reject` profile, one rejection increments `chronel.tasks.rejected` while
`chronel.tasks.retries` stays at zero.

### Monitor the H2 queue

Restart the demo with a two-second sampling interval.

```powershell
java -jar $jar --chronel.metrics.database.enabled=true --chronel.metrics.database.refresh-interval=2s
```

In the second terminal, pause a recurrence and wait for a sample.

```powershell
$customer = 'http://localhost:8080/jobs/customers/123'
Invoke-RestMethod -Method Post -Uri "$customer/pause"
Start-Sleep -Seconds 3
Invoke-RestMethod "$actuator/metrics/chronel.tasks.paused"
Invoke-RestMethod -Method Post -Uri "$customer/resume"
```

The paused gauge should read 1. The same sample updates `chronel.tasks.pending` and `chronel.tasks.overdue`.
Sampling defaults to disabled with a 30-second interval. Use `--chronel.metrics.enabled=false` to disable all Chronel
metrics. See the [meter list](configuration.md#metrics).
