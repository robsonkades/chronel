# Tune performance for your workload

[Documentation](README.md) · [Português (Brasil)](../pt-BR/performance-tuning.md)

Start with the [defaults](configuration.md) and record arrival rate, confirmed completions per second, P95 time to
start, handler duration, overdue tasks and connection wait time. Use the same data, arrival pattern, database layout and
durability settings in every comparison.

## Choose one experiment

These are starting points for a controlled test. Keep the smallest change that meets your delay target without
increasing errors or backlog.

| Workload                    | First experiment                                                                                        | Stop increasing concurrency when                                   |
|-----------------------------|---------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------|
| Low volume                  | Keep 4 slots, batch size 4 and a 1 s poll interval. Measure an insert from another node.                | The start delay meets the target. Shorter polling adds idle reads. |
| Waiting on external I/O     | Test 4 then 8 slots with bounded HTTP timeouts.                                                         | Downstream throttling, failures or waits increase.                 |
| CPU-bound                   | Cap a dedicated Spring pool near the CPU budget left for handlers. Match the slot limit to that budget. | CPU saturates or P95 rises without a throughput gain.              |
| High volume, short handlers | With 8 free slots, compare batches of 4 and 8. Test grouped success commits separately.                 | Lock waits, confirmation time or recovery increase.                |
| Frequent recurrences        | Measure skipped times and P95 as well as throughput. Compare layouts in separate test databases.        | Skips appear or ordering requirements are no longer met.           |
| Multiple instances          | Start with the same total slot budget split between two JVMs.                                           | More nodes add contention without reducing overdue work.           |

For example, 40 requests/s with an average 200 ms spent in the handler occupy about 8 slots on average. That estimate
excludes bursts, dispatch and confirmation. Test extra headroom against real limits. With one worker per instance, the
following example tests eight slots and a shorter idle wait. Change one property per trial to identify its effect.

```properties
chronel.workers=8
chronel.batch-size=4
chronel.poll-interval=250ms
chronel.batch-completions=false
```

## Check the actual limits

- **Scheduler.** A two-thread `ThreadPoolTaskScheduler` can limit that pool to two active claims even with eight slots.
  A batch larger than free capacity cannot fill extra slots.
  Check [scheduler selection](scheduling.md#choose-a-spring-scheduler).
- **HikariCP.** Count concurrent borrowers, including application requests, handlers holding JDBC transactions,
  acquisition, renewals and completions. A slot does not continuously hold a connection. If three replicas each use
  `spring.datasource.hikari.maximum-pool-size=12`, budget up to 36 connections for those pools plus other clients and
  rollout overlap. Check connection wait times before changing the limit.
- **Polling.** Local submissions signal the worker after commit. Earlier polling mainly helps remote submissions and
  future deadlines. Compare idle query volume before shortening the interval.
- **Recovery.** Keep the lease at least twice the heartbeat interval. Check renewal latency during GC pauses and
  database contention. Shorter leases can increase repeated work.

## Compare database options

PostgreSQL and SQL Server support grouped completions. MySQL requires `mysql-striped` for grouping. H2 completes
individually. Test `chronel.batch-completions=true` only with idempotent handlers that tolerate shared rollback. A group
may wait up to 2 ms to form.

For SQL Server, compare `auto` and `sqlserver-output` on a standard queue before testing striped mode. For MySQL, keep
the binary log and durability settings representative. For PostgreSQL, compare `auto` and `registry` when workers serve
different task sets. See [database prerequisites](databases.md).

Repeat the winning setup under sustained load and during a worker restart. Revert the last change if fewer tasks
complete or delays grow. Use [benchmarks](benchmarks.md) for context and [monitoring](observability.md) to track
regressions.
