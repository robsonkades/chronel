# Chronel examples

[Guia em português](../docs/pt-BR/demo.md) · [English walkthrough](../docs/en/demo.md) · [HTTP requests](examples.http)

The [examples](src/main/java/io/github/robsonkades/chronel/demo/examples) directory contains 14 feature packages and one
shared logging package.
Run the demo from the repository root with JDK 25. The default profile is `pools`.
H2 contains [five sample invoices and three seats](src/main/resources/demo.sql). Restarting resets all data.
The demo sends no external email and never charges a customer.

```powershell
.\mvnw.cmd -pl chronel-demo -am package
$jar = '.\chronel-demo\target\chronel-demo-0.1.0-SNAPSHOT.jar'
java -jar $jar --server.address=127.0.0.1
```

To build a standalone executable, follow
the [GraalVM Native Image guide](../docs/en/development.md#graalvm-native-image). The Spring profile named `native`
selects a JDK scheduler and is independent of the Maven build profile.

## Run with local SQL Server

Stop the H2 demo. On your local SQL Server instance, create a dedicated database once with
`CREATE DATABASE chronel_demo;`. The login needs permission to create tables and indexes and read and write demo data.
Use the JAR built above and PowerShell 7 to enter the password without placing it in the command history.

```powershell
$env:SQLSERVER_PASSWORD = Read-Host 'SQL Server password' -MaskInput
java -jar $jar --spring.profiles.active=sqlserver
```

The [profile](src/main/resources/application-sqlserver.properties) connects to `localhost:1433` as `sa` by default.
Set `SQLSERVER_USERNAME`, `SQLSERVER_PORT` or `SQLSERVER_DATABASE` to override these defaults. The profile trusts the
local server certificate, binds HTTP to `127.0.0.1` and disables the H2 console.

The profile activates `pools` and initializes the Chronel queue and [sample tables](src/main/resources/demo-sqlserver.sql).
Try [the same HTTP requests](examples.http). Restarting preserves payments, seat reservations and recurring task keys.
To start over, point `SQLSERVER_DATABASE` at a new empty database.

## Find a feature

| Package                                                                                                            | API                               | Profile to run | What to observe                                                                                  |
|--------------------------------------------------------------------------------------------------------------------|-----------------------------------|----------------|--------------------------------------------------------------------------------------------------|
| [enqueue](src/main/java/io/github/robsonkades/chronel/demo/examples/enqueue/InvoiceDelivery.java)                  | `enqueue` + `@ChronelTask`        | `pools`        | Queue invoice 1001 and track delivery by `TaskKey`. A missing invoice rolls back the submission. |
| [schedule](src/main/java/io/github/robsonkades/chronel/demo/examples/schedule/SeatReservations.java)               | `schedule(input, id, when)`       | `pools`        | Release an unconfirmed seat after 30 seconds. The hold and task share a transaction.             |
| [recurring](src/main/java/io/github/robsonkades/chronel/demo/examples/recurring/CustomerStatements.java)           | `scheduleRecurring`               | `pools`        | Calculate customer balances with a fixed rate, a fixed delay and a zoned cron expression.        |
| [pauseresume](src/main/java/io/github/robsonkades/chronel/demo/examples/pauseresume/ScheduleControls.java)         | `pause` / `resume`                | `pools`        | Stop one customer's updates while other customers continue.                                      |
| [cron](src/main/java/io/github/robsonkades/chronel/demo/examples/cron/InvoiceReconciliation.java)                  | `@ChronelScheduled(cron)`         | `pools`        | Compare billed and paid amounts every second.                                                    |
| [fixedrate](src/main/java/io/github/robsonkades/chronel/demo/examples/fixedrate/ExportIndex.java)                  | `@ChronelScheduled(fixedRate)`    | `pools`        | Publish the list of available exports every ten seconds.                                         |
| [fixeddelay](src/main/java/io/github/robsonkades/chronel/demo/examples/fixeddelay/MailboxCleanup.java)             | `@ChronelScheduled(fixedDelay)`   | `pools`        | Remove deliveries older than one day, waiting a minute after each run.                           |
| [schedulers](src/main/java/io/github/robsonkades/chronel/demo/examples/schedulers/QuarterlyExports.java)           | `scheduler`                       | `pools`        | Run CSV exports on the pool qualified as `finance`.                                              |
| [taskbeans](src/main/java/io/github/robsonkades/chronel/demo/examples/taskbeans/AccountTasks.java)                 | `Task.OneTime` / `Task.Recurring` | `beans`        | Select two beans for the same input type and register a recurring summary.                       |
| [priority](src/main/java/io/github/robsonkades/chronel/demo/examples/priority/ShipmentPriority.java)               | `schedule(..., priority)`         | `priority`     | Dispatch express before standard when the due times match.                                       |
| [retry](src/main/java/io/github/robsonkades/chronel/demo/examples/retry/PaymentReceipt.java)                       | `max-attempts` / `retry-delay`    | `retry`        | Observe retries and resume an exhausted receipt after payment.                                   |
| [rejection](src/main/java/io/github/robsonkades/chronel/demo/examples/rejection/RejectOnceScheduler.java)          | `RejectedExecutionException`      | `reject`       | Reject a submission before execution and release its claim without consuming a retry.            |
| [customschedule](src/main/java/io/github/robsonkades/chronel/demo/examples/customschedule/SettlementSchedule.java) | `Schedule.next`                   | `custom`       | Skip weekends and bank closures for a 9 AM settlement in São Paulo.                              |
| [shutdown](src/main/java/io/github/robsonkades/chronel/demo/examples/shutdown/EndOfDay.java)                       | `ChronelShutdown.request()`       | `shutdown`     | Total payments and close the application from a handler.                                         |

[JobController](src/main/java/io/github/robsonkades/chronel/demo/examples/schedule/JobController.java) handles both
`POST /jobs` and `GET /jobs`.
Each request schedules invoice 1001 for 30 seconds later and returns its task key as plain text.
The [shared log helper](src/main/java/io/github/robsonkades/chronel/demo/examples/support/JobLog.java) adds the thread
name and virtual-thread flag so you can compare scheduler profiles.

## Read the example Javadoc

The package summaries explain how to run each example and what result to expect.
Generate the local reference from the repository root, including package-private handlers.

```powershell
.\mvnw.cmd -pl chronel-demo -am "-DdetectOfflineLinks=false" compile javadoc:javadoc-no-fork
```

On Linux or macOS, run `./mvnw -pl chronel-demo -am -DdetectOfflineLinks=false compile javadoc:javadoc-no-fork`.
Open `chronel-demo/target/reports/apidocs/index.html` in a browser.

## Try the default profile

Open [examples.http](examples.http) in IntelliJ IDEA. Run the requests individually or use a second PowerShell terminal.

```powershell
$base = 'http://127.0.0.1:8080'
$key = Invoke-RestMethod -Method Post "$base/invoices/1001/send"
Invoke-RestMethod "$base/deliveries/$($key.id)"
```

Repeat the GET until `deliveredAt` contains a timestamp. See the [walkthrough](../docs/en/demo.md) for the remaining
requests.

## Run a specific profile

Stop the current process and replace `priority` with the profile in the table.

```powershell
java -jar $jar --server.address=127.0.0.1 --spring.profiles.active=priority
```

- `priority` uses one worker. Look for `Dispatched express` before `Dispatched standard`. Priority breaks ties in
  acquisition. With multiple workers, completion order can differ.
- `beans` prints open invoices [1002] and paid invoices [1005] for customer 456. The summary counts two unpaid invoices.
- `retry` starts with a partially paid invoice. Follow the [retry requests](retry.http) after the third attempt. The
  fourth attempt issues the receipt.
- `custom` prints the next settlement time at startup. A custom rule runs through `Task.Recurring` because the worker
  needs the Java implementation.
- `shutdown` runs without an HTTP server, prints the total received and closes the Spring context.

See the [scheduler profiles](../docs/en/demo.md#choose-a-scheduler) for rejection, virtual threads, native executors and
named pools.
