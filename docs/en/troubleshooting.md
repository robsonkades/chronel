# Diagnose a task that did not run

[Documentation](README.md) · [Português (Brasil)](../pt-BR/troubleshooting.md)

Start with the `TaskKey` returned after a committed submission. Check the environment, schema and database clock. Use a
read-only account for inspection. Replace the sample key with your own, binding parameters when querying from
application code.

```sql
SELECT task_name, task_id, scheduled_time, execution_time, paused,
       picked, last_heartbeat, consecutive_failures, last_failure
FROM chronel_task
WHERE task_name = 'invoice.send.v1' AND task_id = 'invoice-42';
```

`scheduled_time` is the nominal schedule. `execution_time` determines eligibility for the current attempt and can move
after a failure. Compare timestamps in the same time zone. On MySQL, check that the connection uses UTC.

## Read the row before acting

| Observation                       | Next check                                                                            | Safe response                                                                                                       |
|-----------------------------------|---------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|
| No row                            | Did the caller commit? Could a one-time task have succeeded?                          | Check the business effect before resubmitting. Chronel has no permanent completion history.                         |
| `paused` is set                   | Check operator actions, failure count and schedule validity.                          | Correct the cause, verify authorization and call `resume(key)`. An overdue task can start immediately.              |
| `execution_time` is in the future | Compare it with the intended time and `chronel.retry-delay`.                          | Wait for the due time or fix the submission logic.                                                                  |
| Due, unpaused and unclaimed       | Check worker activation, startup delay, registered names and pool capacity.           | Restore a compatible worker and observe whether the backlog falls.                                                  |
| `picked` is set                   | Observe `last_heartbeat` over several intervals and check the owner's logs.           | Allow the handler to finish or the lease to expire. A worker with the matching definition must recover the attempt. |
| Repeated failures                 | Check the exception class, application logs, payload version and downstream timeouts. | Fix the cause before resuming exhausted work. A recurring task may already have advanced.                           |

Never release a claim by manually clearing `picked`, tokens or heartbeat fields. The original handler may still be
running. See [ownership and retries](execution.md).

## If the application fails to start

- **No scheduler bean.** Check `chronel.enabled`, auto-configuration and whether Spring has a single candidate or
  primary `DataSource`. Verify the transaction manager, JDBC template and Jackson mapper.
- **Missing table, column or index.** Compare the active schema with the [installer](database-migrations.md) and
  acquisition mode. A property change alone cannot create striped objects.
- **Unresolved scheduler or duplicate definition.** Check qualifiers, profiles, eager singleton registration and unique
  names. The [demo](demo.md#choose-a-scheduler) includes an intentionally invalid profile.

## If work is slow or control fails

A `false` result from `pause` or `resume` can indicate a missing row or a definition absent from the local registry.
Check both parts of the key and the local application before trying again.

For increasing delay, compare [pool availability, rejections and recoveries](observability.md) with database connection
waits. Rejected handoffs can be released without charging a handler retry. Collect the time range, task name, redacted
key, deployment version and relevant metrics before escalating. Exclude payloads, credentials and ownership tokens.
