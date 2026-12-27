# Task execution and shutdown

[Documentation](README.md) · [Português (Brasil)](../pt-BR/execution.md)

## Execution contract

- The starter uses [uuidv7](https://github.com/robsonkades/uuidv7) 1.3.0 for
  automatic task IDs, worker IDs and a fresh ownership token per attempt.
  Explicit IDs and the fixed `recurring` ID are preserved. Existing UUID columns
  and outstanding tokens remain valid.
- A submission commits or rolls back with its caller. A duplicate primary key causes a
  constraint violation, which can roll back the transaction. Successful one-time work
  releases its key. There is no permanent deduplication receipt.
- A single poller per instance reserves up to the available slots and the batch limit.
  Each acquisition gets a fresh token. The transaction commits before any handler starts.
  Handlers use the [selected scheduler](scheduling.md#choose-a-spring-scheduler). Locked rows can be skipped, so
  concurrent execution
  has no strict FIFO guarantee. Server databases supply the time for lease decisions.
  Embedded H2 shares the JVM clock.
- If half a heartbeat interval has elapsed since acquisition began, the
  worker rechecks and renews ownership just before starting the handler,
  including on a host scheduler. If it cannot confirm ownership, it skips
  the invocation. Fast dispatch requires no extra database round trip.
- Local submissions and resumes signal the poller after commit. A completed handler
  releases its slot and wakes the poller. The periodic scan covers other nodes and future
  deadlines. Simultaneous wakeups share a pending signal. Idle waits have up to 10% jitter.
- Heartbeats and completions require a live token. Recovery charges an expired attempt
  against the retry budget. A former owner may already have caused an external effect.
  Make handlers idempotent. Interruption is cooperative. The local monotonic deadline runs from the start
  of acquisition or the last confirmed renewal request. An exception or stalled JDBC call cannot extend it.
  At expiry the worker requests interruption, stops renewing, skips acknowledgement and retains the slot
  until the handler returns. Deduplicate external effects using a stable operation ID. Tokens change on retries.
- Idle selections with `maxConcurrency` space out queries up to `chronel.poll-interval`. A local submission
  or resume invalidates that name's idle delay after commit. Poll failures use randomized exponential backoff
  capped at 30 s. Only shutdown can shorten this wait.
- Retries retain the original payload and nominal time. Exhaustion pauses one-time work
  until an explicit resume. A recurring instance advances and resets its budget.
  If recovery exhausts the budget and cannot calculate a valid next time,
  it logs the definition name and pauses that task so other expired leases can recover.
  Fix the schedule before resuming the task.
- Recurring instances reuse one row. Cron and fixed rate skip elapsed slots. Fixed delay
  starts at completion. Interval schedules first run one interval after registration.
  Startup preserves existing rows. A change to a static schedule affects its next
  rearm. Typed recurrences use the schedule stored at submission.
- The starter currently has no execution history, persistent node registry, global rate
  limiter, dashboard or automatic schema migration. Unregistered names stay
  in the table. Only a worker with a matching definition can process them.

## Graceful shutdown

When Spring closes the application context, including a normal JVM shutdown
on `SIGTERM`, the worker stops polling and starting jobs. A reservation that
returns during shutdown is released without spending a retry. The same applies
to an invocation waiting in a host scheduler. Pending work stays available to
other instances or to this instance after restart.

Running handlers keep their leases while they finish. The worker waits for
their completion transactions, including grouped commits and normal failure
handling, before stopping its own executors. A lost lease can still interrupt
a handler. The worker never shuts down a scheduler supplied by the application.

To close Spring from inside a handler, inject `io.github.robsonkades.chronel.scheduler.ChronelShutdown`
and call `shutdown.request()`, then let the handler return. This bean is
available when the worker is enabled. The first request closes admission
and starts a separate thread that closes the application context. Repeated
requests are safe. Do not wait for shutdown from inside the handler.

Calling `context.close()` directly inside a handler can destroy the data
source before the handler returns. Chronel logs the misuse and leaves that
claim to expire. Recovery may execute the task again.

There is no fixed drain deadline in Chronel. Use timeouts on handler I/O and
allow enough time for the longest job and its database commit before the
platform forcibly terminates the process. A forced kill skips graceful shutdown.
Remaining claims are subject to normal lease expiry and recovery.

See [worker settings](configuration.md)
and [completion batches](databases.md#postgresql-sql-server-and-mysql-completion-batches).
