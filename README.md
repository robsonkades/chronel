# Chronel Scheduler

*Every job. Right on
time.* · [GitHub](https://github.com/robsonkades/chronel) · [Release notes](RELEASE_NOTES.md) · [Release guide](RELEASING.md)

Chronel schedules one-time and recurring jobs in Spring Boot using your existing SQL database.
Each customer can have an independent schedule and payload. Workers across application instances share the
`chronel_task` table.

Java 25 · Spring Boot 4.2.1 · PostgreSQL · MySQL · SQL Server · H2

**~75k job completions/s** in separate 60-second benchmarks on PostgreSQL, MySQL and SQL Server.
Each run used five JVMs and a handler that only incremented a
counter. [See throughput, P95 latency and test settings](docs/en/benchmarks.md).

[Quick start](#quick-start) · [Run the demo](docs/en/getting-started.md) · [Documentation](docs/en/README.md) · [Português (Brasil)](docs/pt-BR/README.md)

## Quick start

Schedule an invoice for processing ten seconds after startup. [Add the starter](#maven)
and [install the queue](docs/en/installation.md#install-the-queue), then put this class in a package scanned by your
Spring Boot application.

```java
import java.time.Instant;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.ChronelTask;

@Configuration(proxyBeanMethods = false)
class InvoiceJobs {
    record Invoice(long number) {
    }

    @ChronelTask("process-invoice")
    public void process(final Invoice invoice) {
        System.out.println("Processing invoice " + invoice.number());
    }

    @Bean
    ApplicationRunner scheduleInvoice(final ChronelScheduler scheduler) {
        return args -> scheduler.schedule(new Invoice(1001), Instant.now().plusSeconds(10));
    }
}
```

Each application start queues one job. Keep the application running and look for `Processing invoice 1001` in the
worker's console.
For immediate processing, use `scheduler.enqueue(new Invoice(1001))`. For a daily reminder,
see [recurring invoices with cron](docs/en/recipes.md#offer-immediate-delayed-and-recurring-delivery).

## Maven

Add the starter from [Maven Central](https://central.sonatype.com/artifact/io.github.robsonkades/chronel-spring-boot-starter/0.1.0)
to your Spring Boot application.

```xml
<dependency>
    <groupId>io.github.robsonkades</groupId>
    <artifactId>chronel-spring-boot-starter</artifactId>
    <version>0.1.0</version>
</dependency>
```

For a local test with the H2 driver on the classpath and an in-memory database, add this line to
`application.properties` to create the queue at startup.

```properties
spring.sql.init.schema-locations=classpath:io/github/robsonkades/chronel/scheduler/schema-h2.sql
```

## Documentation

| Guide                                                                                                                                                                                                                                                                                                                                                                  | What you can do                                                       |
|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------|
| <a name="run-the-demo"></a>[First invoice](docs/en/getting-started.md)                                                                                                                                                                                                                                                                                                 | Run an invoice job with Spring Boot and in-memory H2.                 |
| [Demo profiles and customer controls](docs/en/demo.md)                                                                                                                                                                                                                                                                                                                 | Try scheduler profiles and pause a single customer’s recurring tasks. |
| <a name="embed-the-starter"></a><a name="install-the-queue"></a>[Starter and queue installation](docs/en/installation.md)                                                                                                                                                                                                                                              | Add the starter and choose the SQL script for your database.          |
| <a name="register-annotated-methods"></a><a name="choose-a-spring-scheduler"></a><a name="schedule-recurring-work-per-customer"></a><a name="register-beans-programmatically"></a>[Scheduling and recurrence](docs/en/scheduling.md)                                                                                                                                   | Register handlers and submit one-time or recurring work.              |
| <a name="one-queue-model-across-dialects"></a><a name="optional-sql-server-acquisition"></a><a name="optional-indexed-registry"></a><a name="sql-server-queues-with-frequent-recurrence"></a><a name="mysql-queues-with-frequent-recurrence"></a><a name="postgresql-sql-server-and-mysql-completion-batches"></a>[Databases and striped queues](docs/en/databases.md) | Compare standard queues, striped queues and indexed registries.       |
| <a name="execution-contract"></a><a name="graceful-shutdown"></a>[Execution, recovery and shutdown](docs/en/execution.md)                                                                                                                                                                                                                                              | Understand retries, lease recovery and graceful shutdown.             |
| <a name="configuration"></a><a name="metrics"></a>[Configuration and metrics](docs/en/configuration.md)                                                                                                                                                                                                                                                                | Look up property defaults, limits and Micrometer meters.              |
| <a name="security-boundaries"></a><a name="stored-data-and-upgrades"></a>[Security and upgrades](docs/en/security.md)                                                                                                                                                                                                                                                  | Review access controls and stored payloads before upgrading.          |
| <a name="api-documentation"></a><a name="source-layout"></a><a name="intellij-idea-inspections"></a>[Javadoc and source code](docs/en/development.md)                                                                                                                                                                                                                  | Generate the API reference and find the implementation.               |
| <a name="engineering-studies"></a><a name="historical-measurements"></a>[Throughput and latency benchmarks](docs/en/benchmarks.md)                                                                                                                                                                                                                                     | Compare throughput and latency under a synthetic workload.            |

## Production guides

Start with the [production checklist](docs/en/production-guide.md) before deploying your first worker.

- **Application
  design** · [Best practices](docs/en/best-practices.md) · [Invoice recipes](docs/en/recipes.md) · [Database migrations](docs/en/database-migrations.md)
-
**Capacity** · [Performance tuning](docs/en/performance-tuning.md) · [Scaling across instances](docs/en/scalability.md)
- **Operations** · [Prometheus and Grafana](docs/en/observability.md) · [Troubleshooting](docs/en/troubleshooting.md)

## Modules

- [chronel-spring-boot-starter](chronel-spring-boot-starter) provides Spring Boot auto-configuration, the scheduling
  API, JDBC persistence and workers.
- [chronel-cron](chronel-cron) parses cron expressions with seconds in the first field. See [NOTICE](NOTICE) for
  attribution.
- [chronel-demo](chronel-demo/README.md) demonstrates invoice scheduling and per-customer controls.

## Contributing

Read the [contribution guide](CONTRIBUTING.md) and [code of conduct](CODE_OF_CONDUCT.md),
or [open an issue](https://github.com/robsonkades/chronel/issues/new/choose). For suspected vulnerabilities, follow
the [private reporting instructions](CONTRIBUTING.md#private-reports).
