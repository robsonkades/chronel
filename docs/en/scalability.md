# Scale across application instances

[Documentation](README.md) · [Português (Brasil)](../pt-BR/scalability.md)

Use one shared database and schema for a logical queue. Workers coordinate through row locks and time-limited claims.
Every attempt gets an ownership token. A worker that loses ownership cannot confirm the old attempt, but its external
effects may already have happened.

## Separate submission from execution

On an API instance that should only submit, pause or resume work, keep the starter enabled and set the following
property.

```properties
chronel.worker-enabled=false
```

The submission API still needs local task definitions. This instance does not poll, recover expired attempts or register
static recurring rows. Remote workers discover committed submissions through polling.

On each worker instance, deploy the matching definitions and use the same acquisition mode and lease policy.

```properties
chronel.worker-enabled=true
chronel.workers=4
chronel.batch-size=4
```

Two such instances offer up to eight concurrent slots with the standard single worker per context. A smaller Spring pool
or a slow dependency can limit useful concurrency. `chronel.workers` is local. Enforce any shared downstream quota
separately.

## Avoid creating extra schedules

Static recurring definitions use the same `(name, "recurring")` key across matching workers. Each call to
`scheduleRecurring` creates a fresh key. Calling it in every replica's startup hook creates multiple independent
schedules. Let one business transaction create the schedule and persist its key under a unique subscription ID.
See [recipes](recipes.md).

## Add a replica safely

1. Verify compatible DTOs, consistent clocks and enough connections for another pool. For different handler sets, verify
   that at least one live worker serves each name. A [registry](databases.md#optional-indexed-registry) filters names
   and does not assign exclusive ownership to a node.
2. Start a second replica against a test queue. Submit distinct one-time tasks from the producer and verify their
   effects by business ID. Compare per-instance activity, overdue tasks and database waits.
3. Stop one worker gracefully. Verify that another compatible worker handles new work. Separately simulate abrupt loss
   in staging and wait for lease expiry, recovery scanning and any retry delay.
4. Keep the replica only if throughput or start delay improves within the database budget. If locks or connection waits
   increase, restore the previous count and [tune one limit at a time](performance-tuning.md).
