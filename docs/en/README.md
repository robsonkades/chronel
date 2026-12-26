# Chronel Scheduler documentation

[Repository](../../README.md) · [Português (Brasil)](../pt-BR/README.md)

Chronel schedules one-time and recurring tasks for Spring Boot. Each customer can have a separate schedule and payload.
Workers coordinate through the shared JDBC table `chronel_task`.

This guide covers `0.1.0-SNAPSHOT`, built with Java 25 and Spring Boot 4.2.1.

## Try Chronel

1. [Schedule your first invoice](getting-started.md) in an in-memory H2 database.
2. [Explore the demo](demo.md) to compare Spring schedulers, pause one customer and inspect Micrometer metrics.

## Integrate an application

- [Add the starter and install the queue](installation.md) for PostgreSQL, MySQL, SQL Server or H2.
- [Apply database migrations](database-migrations.md) manually or with Flyway or Liquibase.
- [Register handlers and schedule tasks](scheduling.md) with annotations or Java beans.
- [Try the invoice recipes](recipes.md) for immediate, delayed and recurring work.
- [Review task design best practices](best-practices.md) for transactions, idempotency and retries.

## Deploy and operate a queue

- [Prepare for production](production-guide.md) with a rollout checklist, staging tests and rollback steps.
- [Monitor the queue](observability.md) with Prometheus and Grafana.
- [Diagnose a task that did not run](troubleshooting.md) using the stored key, row state and metrics.
- [Scale across instances](scalability.md) and separate producers from workers.
- [Tune performance](performance-tuning.md) for low volume, high throughput, CPU, I/O and frequent recurrences.
- [Compare throughput and latency](benchmarks.md) on SQL Server, MySQL and PostgreSQL and learn how to test your
  workload.

## Reference and behavior

- [Understand execution and shutdown](execution.md), including reservations, retries and recovery.
- [Compare database layouts](databases.md), the indexed registry and completion batches.
- [Look up configuration and metrics](configuration.md), including defaults and limits.
- [Review security boundaries](security.md) for authorization, stored JSON and upgrades.

## Work on Chronel

- [Generate Javadoc and locate the source](development.md) for the starter and cron parser.
