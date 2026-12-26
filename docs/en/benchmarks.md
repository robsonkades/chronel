# Throughput and latency benchmarks

[Documentation](README.md) · [Português (Brasil)](../pt-BR/benchmarks.md)

At **75,000 scheduled occurrences per second**, all three databases confirmed all 4.5 million occurrences due in each
test, including those completed after measurement ended. Throughput was similar, but the time to start a handler varied.
On SQL Server, 95% of the tasks confirmed during the window started within 146 ms of their due time. The corresponding
figures were 359 ms on MySQL and 561 ms on PostgreSQL.

These results come from December 24, 2026. Each database had one 60-second window at this load, with a synthetic handler
that made no external calls. Use these results to plan a test with your own application.

## Results at 75,000 occurrences per second

| Database                         | Completions in 60 s | Average per second | P95 time to start | P95 start to confirmation |
|----------------------------------|--------------------:|-------------------:|------------------:|--------------------------:|
| SQL Server 2025                  |           4,502,323 |          75,038.72 |            146 ms |                     65 ms |
| MySQL 8.0.46 with binary logging |           4,498,659 |          74,977.65 |            359 ms |                    152 ms |
| PostgreSQL 16.16                 |           4,489,955 |          74,832.58 |            561 ms |                    165 ms |

Each completion represents one occurrence successfully committed to the database. A batch transaction can commit
multiple occurrences. The first P95 measures the time from the scheduled due time to handler entry. The second measures
the time from handler entry to Spring's after-commit callback. To obtain an end-to-end P95, measure the full interval
for each occurrence before calculating the percentile.

### Why do the totals differ from 4.5 million?

The table counts confirmations observed during the 60-second window. Some tasks came due during warmup and finished
during measurement. Others came due in the window and finished after the cutoff.

The audit separately checked each customer and due-time pair. Of the 4.5 million occurrences due in each run, **8,488 on
SQL Server, 19,076 on MySQL and 15,915 on PostgreSQL** were confirmed after the cutoff. These completions count toward
the integrity check and are excluded from the throughput calculation. The audit found zero skipped, duplicate or
outstanding occurrences in all three runs.

## Test setup

- Five JVMs running OpenJDK 25.0.3 shared one queue and one task definition. Each customer had a one-second recurrence,
  with due times spread across the second. The handler incremented a counter without performing business I/O.
- Each JVM ran four `TaskWorker` instances sharing a Hikari pool of up to 18 connections. The starter creates one worker
  per Spring context by default. The `chronel.workers` property controls concurrency within each worker. Increasing it
  does not create the three extra workers used in the test.
- The runs used virtual threads, disabled Chronel metrics, `chronel.poll-interval=10ms`, `chronel.batch-size=512` and
  `chronel.batch-completions=true`. Databases ran one at a time in containers with a 5 GiB memory limit.
- Each run had 8 seconds of warmup and 60 seconds of measurement. Workers continued accepting tasks for another 500 ms.
  They then finished work in progress, and the audit compared events against the final queue state.

| Database         | `chronel.acquisition` | `chronel.workers` per worker | Test conditions                                                  |
|------------------|-----------------------|-----------------------------:|------------------------------------------------------------------|
| SQL Server 2025  | `sqlserver-striped`   |                        1,024 | 32 lanes, compatibility level 170                                |
| MySQL 8.0.46     | `mysql-striped`       |                        1,536 | 32 lanes, `sync_binlog=1` and `innodb_flush_log_at_trx_commit=1` |
| PostgreSQL 16.16 | `registry`            |                        1,024 | Standard queue with an indexed registry                          |

These profiles use different concurrency limits and [queue layouts](databases.md). Striped queues order work within each
lane. Consider this difference if your application requires queue-wide ordering.

## What changed at higher loads

A **skip** occurs when a recurrence advances past a due time without confirming the corresponding execution. A run
passed only if the audit found consistent results with no skips from warmup onward, duplicates, outstanding occurrences,
discrepancies, errors or warnings.

| Scenario                               | Result                                                                                                                               |
|----------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------|
| MySQL with binary logging, 76,000/s    | One run passed. All 4,560,000 occurrences were confirmed, including 11,884 after the cutoff.                                         |
| MySQL with binary logging, 80,000/s    | Two runs with four workers per JVM recorded 168,574 and 386,353 skips during measurement.                                            |
| MySQL without binary logging, 80,000/s | One run passed with 1,024 slots per worker. Both concurrency and logging changed, so the effect of logging alone cannot be isolated. |
| SQL Server, 80,000/s                   | Both runs confirmed every occurrence due in the window but failed because of 962 and 1,546 skips during warmup.                      |

PostgreSQL was tested only at 75,000/s in this comparison. Short windows cannot establish sustained database capacity.
An average close to the offered rate can hide delays and skips.

## How to assess your application

1. Use an isolated environment with the intended production schema, durability settings, connection pool and concurrency
   limits. Define the target arrival rate and acceptable delay before starting.
2. Start with the [default settings](configuration.md) and a representative handler. Include realistic scheduling
   patterns, payload sizes and external call costs using test services.
3. Increase load in steps. Repeat each step and vary one setting at a time. Record the P95 time to start, confirmed
   completions per second and changes in the overdue queue, including during warmup.
4. Compare expected occurrences against confirmed completions and check for outstanding work after the workers
   finish. [Chronel metrics](configuration.md#metrics) help track delays and execution. A successful handler return
   precedes the commit and cannot establish that the database confirmed the occurrence.
