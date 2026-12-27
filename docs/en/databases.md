# Queue layouts and acquisition modes

[Documentation](README.md) · [Português (Brasil)](../pt-BR/databases.md)

Start with the [installer for your database](installation.md#install-the-queue).
For queue-wide ordering, use the standard layout. Striped queues order work within each lane.

## One queue model across dialects

The four base installers use a single `chronel_task` table with the same 16
logical fields, the same `(task_name, task_id)` identity and a constraint
for claim ownership. `ChronelScheduler`, `TaskWorker` and `TaskStore` share
submission, retry, lease recovery and recurrence behavior. `TaskGateway`
adapts database clocks, data types, locking and batch operations.

PostgreSQL and SQL Server both index available work by due time followed
by priority and the task key. PostgreSQL indexes only active heartbeats
in `chronel_expired`. The SQL Server installer indexes `(picked, last_heartbeat)`.
MySQL and H2 include the eligibility flags in the due index keys.
All four standard installers support the [optional indexed handler registry](#optional-indexed-registry).
By default they create only the queue. Both striped installers include the registry.

The three server tests used READ COMMITTED. Validate changes to isolation on
the target database. Store MySQL timestamps in UTC.

The four standard installers create only tables, constraints and indexes. Default acquisition reads
server time separately and binds the cutoff to `execution_time <= ?`. Java generates
one UUIDv7 for each locked row. A fresh server time after locking starts the leases.
Both reads and the writes share one transaction. PostgreSQL joins the locked keys
to parameterized `VALUES` rows, with up to 8,192 rows per statement. MySQL and
SQL Server use JDBC batch updates by primary key.

For SQL Server, keep the default JDBC Unicode settings. The gateway types
the ASCII task name and ID parameters as `VARCHAR(128)` in lookup and write
predicates so the server can seek the indexed keys. JSON payloads are bound
separately as Unicode and stored in `NVARCHAR(MAX)`. This change requires
no schema migration or pool-wide driver override.

## Optional SQL Server acquisition

Set `chronel.acquisition=sqlserver-output` to send selection, lease start and
claim updates in a single JDBC request inside the existing transaction.
Before enabling this option, check that the filtered index `chronel_due` exists.
Use `auto` if a different index name or an enabled update trigger prevents using this query.

When the worker polls a single task name and the database has
READ_COMMITTED_SNAPSHOT enabled, the gateway first reads the earliest eligible
time for that name from the filtered index. This read runs in the same JDBC
request. It bounds the locking query for that poll only. Resumed tasks and
late submissions can move the bound back on the very next poll. Acquisition
still checks eligibility and ownership under locks. The gateway checks the
database setting at initialization. Other selections retain the original
locking query.

The request reads the server clock, locks up to 512 eligible rows, then
reads the clock again for the lease. Java supplies a UUIDv7 for each available
slot. The update checks the locked version and returns the payload, due time
and slot through `OUTPUT`. The gateway restores the selection order before
returning claims. The handler still starts after commit. The previous limit was 256 rows. Set
`chronel.batch-size` to 256 or less to keep that bound. Completion writes
remain paged at 256 rows. A larger configured batch size can require more polls. Switch back to `auto` for the original
JDBC batch update. Both paths support `chronel.batch-completions`.

## Optional indexed registry

For a standard queue, run the command below and the standard installer in
the **same database session**. This also works for an existing queue.
Set `chronel.acquisition=registry` in the application after installation.
The Spring property alone does not initialize the database session.

| Database    | Run before the installer                                               |
|-------------|------------------------------------------------------------------------|
| H2 or MySQL | `SET @chronel_acquisition = 'registry';`                               |
| PostgreSQL  | `SET chronel.acquisition = 'registry';`                                |
| SQL Server  | `EXEC sys.sp_set_session_context N'chronel.acquisition', N'registry';` |

Keep the task name collation identical in both tables. The existing PostgreSQL
setting `postgresql-join` remains valid and uses the same table. SQL Server uses
the single-request grant described above and requires `chronel_due` in this mode.

Each worker publishes the sorted set of supported names in one transaction.
Both acquisition and recovery filter by registry ID. Nodes with the same
names reuse that ID. Each scheduler pool can select a narrower set. Registries
contain no payloads, attempts or leases. Give workers SELECT and INSERT access
to `chronel_registry` and UPDATE access for the MySQL and H2 upserts. Remove an
obsolete registry only after all its workers have stopped.

## SQL Server queues with frequent recurrence

For a fresh SQL Server database with a dense set of short recurring jobs,
use
the [striped base installer](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver-striped.sql)
which creates the queue, registry and sequence together.
Enable `chronel.acquisition=sqlserver-striped` and `chronel.batch-completions=true`.
The installer keeps the same task identity and adds a computed column for a
stable range from 0 to 31 based on the task ID. The shared `chronel_turn`
sequence rotates the starting range across JVMs. Grant workers UPDATE access
on this sequence. A sequence gap only changes the starting point. All workers
can serve every range. A poll returns up to 512 tasks from the first
range with eligible rows. **Due time, priority and key ordering apply within
that range.** Use the ordinary installer for ordering across the entire queue.

The clustered index stays in place when leases change. A poll can inspect every
row in a range, including future tasks, and recovery scans the clustered index.
This trades read cost for fewer index writes. Avoid this layout for large
sparse queues or highly skewed IDs. Grouped completion uses `OPENJSON` with
typed keys, tokens and times. Use database compatibility level 130 or higher.
Changing between the two layouts requires a schema migration. Switching the
property alone does not create the required indexes.

## MySQL queues with frequent recurrence

For a fresh MySQL 8.0.16+ InnoDB database, use the
[striped base installer](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql-striped.sql)
which creates both the queue and the registry.
Select `chronel.acquisition=mysql-striped` and `chronel.batch-completions=true`.
Use READ COMMITTED and keep the connection on UTC. This is a separate schema
layout. Migrate existing tables before enabling it.

The server assigns and checks a stable lane from the ID. Gateways use ten low
bits of [`UUID_SHORT()`](https://dev.mysql.com/doc/refman/8.0/en/miscellaneous-functions.html#function_uuid-short)
to rotate the first probe across sessions on one server. The starting lane
shifts by one each round of 32 turns so two alternating groups can visit
both even and odd lanes. This does not guarantee fairness. Use row-based binary
logging when enabled. Other calls or a server restart can change the starting
point. A worker can serve all 32 lanes. A poll locks up to 512 eligible
tasks from one lane using `SKIP LOCKED`. **Ordering by due time, priority and
key applies within that lane.** The primary key stays fixed when the lease
changes. The installer uses `ROW_FORMAT=REDUNDANT` to reserve space for nullable
fixed-width ownership fields. This costs space on idle rows. Polling can scan
a whole lane and recovery can scan the table. Use the ordinary installer
for large sparse queues, skewed IDs or queue-wide order.

After an empty poll, the next poll checks for due work for this registry
before trying any lanes. A busy worker skips that check until the first
lane returns empty. An idle poll normally costs one SELECT. This probe
can still scan many rows on sparse queues. It never replaces the locking
read. The polling interval and wakeup after a local commit are unchanged.

Size the concurrency limit for the time each handler takes and the connections available to it.
The [benchmarks](benchmarks.md) show MySQL results with and without binary logging.

## Many static recurrences

The original striped installers derive the lane from the ID. All keys with ID `recurring` share one lane.
For a **new queue** with many static recurrences due together, compare the ordinary layout with the
alternative [MySQL](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql-static-striped.sql) and
[SQL Server](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver-static-striped.sql) installers.
Choose one installer and use the database's existing striped acquisition mode. The alternative combines
name and ID for `recurring` and preserves the original placement of all other IDs. Logical keys stay the same.

The current worker carries the acquired lane through writes and supports both layouts. **Older workers are
incompatible with the alternative installers.** These scripts do not migrate data. Keep the original schema
during rolling upgrades or if you need to roll back the worker. Spreading a few rows across many lanes reduces
the batch per acquisition. Prefer the ordinary layout for large sparse queues.

On SQL Server with combined grants, an empty page with a limit above one reduces the next probe to one token.
Partial pages adjust the estimate to twice the result size. A full page restores normal capacity.
The first batch after an idle period may need an extra request.

## PostgreSQL, SQL Server and MySQL completion batches

For short idempotent handlers, test `chronel.batch-completions=true` together with
`chronel.batch-size` greater than one. The first successful handler waits up to 2 ms
for others from the same acquisition. Late arrivals can form another group.
The worker keeps renewing leases through the transaction. Once the last participant
has processed the commit or rollback, the worker releases the batch's slots together
and wakes the poller once. Each batch releases its slots independently of slower
handlers from the same acquisition. Polling incurs no additional coalescing delay.
Handler failures use individual transactions. MySQL supports grouped completion only
with `mysql-striped`, using `JSON_TABLE` with up to 512 keys and tokens per
statement. H2 uses an individual transaction for each completion.

Each group locks rows in key order, checks the token and lease against server time
after locking, then deletes successful one-time rows and rearms recurring rows.
Stale claims are excluded. The worker acknowledges custom schedules individually. If a stored schedule
is invalid or fails to advance, only that claim remains for expiry recovery. A persistence failure can
still roll back the **whole group**. The handlers may already have performed external work.
Normal recovery applies to those rows.
Leave grouping off for handlers that need independent completion transactions.

On SQL Server the gateway sorts the ASCII keys before locking them and sends
up to 128 rows per statement with `auto`, 256 with `sqlserver-output` or
`registry`, and 512 with `sqlserver-striped`. All pages in the group share
the transaction. The worker checks active claims twice per heartbeat interval.
A new claim becomes eligible for renewal after half an interval measured from
the start of acquisition. This avoids renewing large groups of recently
admitted jobs about to finish. Each recovery scan can commit multiple independent pages.
Set `chronel.batch-completions=false` to restore individual completion transactions.

The current PostgreSQL installer indexes heartbeats for picked rows only.
Existing installations with the original full index remain compatible.
No migration is required to enable the option.
