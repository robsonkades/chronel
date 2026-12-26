# Deploy Chronel to production

[Documentation](README.md) · [Português (Brasil)](../pt-BR/production-guide.md)

This checklist assumes a persistent database shared by producers and workers. Start on a standard queue with the
following explicit [defaults](configuration.md). Use the matching acquisition mode for a striped queue.

```properties
chronel.enabled=true
chronel.worker-enabled=true
chronel.acquisition=auto
chronel.workers=4
chronel.batch-size=4
chronel.batch-completions=false
chronel.poll-interval=1s
chronel.heartbeat-interval=10s
chronel.lease-duration=60s
chronel.max-attempts=3
chronel.retry-delay=30s
```

## Before accepting traffic

- [ ] Apply the [schema migration](database-migrations.md) before any producer or worker starts. Confirm the target
  schema and verify access with the application's database account.
- [ ] Confirm the JDBC data source, transaction manager and Jackson mapper. In staging, roll back a business transaction
  that submits a task and check that no row remains.
- [ ] Check that every producer and worker agrees on names, payload versions, time zones, limits and retry policy. Set
  `chronel.worker-enabled=false` on [producer-only instances](scalability.md).
- [ ] Review [authorization and payload handling](security.md). Use a test resource to check that a caller cannot pause
  a different customer's task.
- [ ] Set timeouts for external calls. Verify that retries are [idempotent](best-practices.md). Reserve time for the
  longest handler and its completion transaction during shutdown.
- [ ] Check [metrics](observability.md), alert routing and database connection headroom with both old and new replicas
  running.

## Prove the deployment in staging

| Test                                                    | Expected observation                                                                                     |
|---------------------------------------------------------|----------------------------------------------------------------------------------------------------------|
| Schedule a one-time task with a known future time       | The row exists before it is due. After success, its effect is visible and the row is gone.               |
| Pause and resume a recurrence before its first due time | Other instances keep running. The same key can run again after resume.                                   |
| Make a test handler fail once                           | The same input retries after the configured delay. A successful retry clears the one-time row.           |
| Stop a worker gracefully during an active task          | New admissions stop. The active handler and its commit can finish.                                       |
| Terminate an isolated test worker after acquisition     | A compatible worker can recover an expired lease. Check the retry budget and verify the business effect. |

## Roll out and roll back

Deploy compatible consumers before enabling new payloads. Start with one updated worker. Compare delay, confirmed
outcomes, recoveries and overdue work with the previous baseline before adding more replicas. `chronel.startup-delay`
postpones polling and recovery after recurring registration. It cannot replace a migration step.

If failures rise, stop producing the affected payloads. Drain the new workers and check whether the previous version
understands every pending payload and the schema. Roll back application code only when compatible. Otherwise keep
affected work stopped and follow the [schema recovery procedure](database-migrations.md#upgrade-or-recover). Reconcile
external effects before resuming.

For a shutdown requested inside a handler, inject `ChronelShutdown`, call `request()` and return.
See [graceful shutdown](execution.md#graceful-shutdown).
