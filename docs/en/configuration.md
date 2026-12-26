# Configuration

[Documentation](README.md) · [Português (Brasil)](../pt-BR/configuration.md)

| Property                                    | Default   | Effect                                                                                                                            |
|---------------------------------------------|-----------|-----------------------------------------------------------------------------------------------------------------------------------|
| `chronel.enabled`                           | `true`    | Enable the starter                                                                                                                |
| `chronel.worker-enabled`                    | `true`    | Start workers and register recurring rows. Disable for a producer only                                                            |
| `chronel.startup-delay`                     | `0s`      | Wait before this worker starts polling and recovering tasks. Accepts non-negative durations such as `500ms` or `10s`              |
| `chronel.workers`                           | `4`       | Maximum active handlers per application instance                                                                                  |
| `chronel.payload.max-chars`                 | `1048576` | Positive limit on serialized JSON in UTF-16 code units, checked on write and read                                                 |
| `chronel.batch-size`                        | `4`       | Maximum grants per acquisition transaction                                                                                        |
| `chronel.batch-completions`                 | `false`   | Group successful completions on PostgreSQL, SQL Server and `mysql-striped`                                                        |
| `chronel.acquisition`                       | `auto`    | Database default, `registry` on all four databases, `postgresql-join`, `sqlserver-output`, `sqlserver-striped` or `mysql-striped` |
| `chronel.poll-interval`                     | `1s`      | Idle wait between scans, subject to jitter                                                                                        |
| `chronel.heartbeat-interval`                | `10s`     | Delay between renewals and recovery scans                                                                                         |
| `chronel.lease-duration`                    | `60s`     | Expiry threshold, at least two heartbeat intervals                                                                                |
| `chronel.max-attempts`                      | `3`       | Total attempts including the first                                                                                                |
| `chronel.retry-delay`                       | `30s`     | Fixed wait after a failed or expired attempt                                                                                      |
| `chronel.metrics.enabled`                   | `true`    | Enable instrumentation when a Micrometer registry is available                                                                    |
| `chronel.metrics.database.enabled`          | `false`   | Sample table-wide task counts in the background                                                                                   |
| `chronel.metrics.database.refresh-interval` | `30s`     | Wait between samples, minimum `1ms`                                                                                               |

`chronel.workers`, `chronel.max-attempts` and `chronel.batch-size` must be positive.
`chronel.poll-interval`, `chronel.heartbeat-interval` and `chronel.retry-delay` must be at least `1ms`.
See [acquisition modes and completion batches](databases.md).

The delay starts after each worker registers its recurring tasks. The application
can submit work during this time. Submissions retain their original execution
times and cannot wake this worker early. Other instances keep their own timers.

Keep lease and retry settings consistent across nodes. Before production use, validate
contention, timestamp precision and recovery on the intended database and test actual
process failure under load.

## Metrics

See [Prometheus and Grafana](observability.md) for queries and alerts. Use the [tuning guide](performance-tuning.md) to
test changes to concurrency and batch size.

Micrometer is optional. Supply a single or primary `MeterRegistry` to collect
metrics. The [demo](demo.md#metrics) includes Actuator and
the Prometheus registry. Applications choose their own endpoint exposure.

| Meter                          | Type    | What it measures                                                                                                  |
|--------------------------------|---------|-------------------------------------------------------------------------------------------------------------------|
| `chronel.tasks.execution`      | Timer   | Attempts and duration from payload decoding through handler return, grouped by `outcome` (`success` or `failure`) |
| `chronel.tasks.active`         | Gauge   | Attempts currently running for a task definition                                                                  |
| `chronel.tasks.delay`          | Timer   | Time from the current attempt's due time to start, including any pool wait                                        |
| `chronel.tasks.retries`        | Counter | Attempts started after a previous failure                                                                         |
| `chronel.tasks.rejected`       | Counter | Scheduler submissions rejected before the handler started                                                         |
| `chronel.tasks.recovered`      | Counter | Expired claims recovered by this worker after commit                                                              |
| `chronel.pool.active`          | Gauge   | Chronel handlers running in a scheduler                                                                           |
| `chronel.pool.capacity`        | Gauge   | Core pool size when available, otherwise `chronel.workers`                                                        |
| `chronel.pool.available`       | Gauge   | Pool capacity minus running Chronel handlers, floored at zero                                                     |
| `chronel.acquisition.duration` | Timer   | Time spent acquiring work per pool, including empty scans and failed queries                                      |
| `chronel.tasks.pending`        | Gauge   | Unpaused, unclaimed rows, including future work                                                                   |
| `chronel.tasks.overdue`        | Gauge   | Pending rows due at or before the database clock                                                                  |
| `chronel.tasks.paused`         | Gauge   | All paused rows                                                                                                   |

Task meters appear on first use. The `task` tag identifies a registered definition.
The `scheduler` tag identifies the resolved bean or the `virtual` fallback. Aliases
share one pool. Customer IDs, instance keys and payloads are excluded. Recovery
is counted per instance. A handler can succeed even if its later database
confirmation fails. Keep the application and database clocks synchronized for
delay measurements. Negative delays are recorded as zero.

Pool availability is an estimate. Shared executors may also run other work,
and `chronel.workers` limits concurrent claims across all pools in this instance.
The acquisition query reads the due time and failure count with each claim.

The last three gauges require `chronel.metrics.database.enabled=true`. Each sampler
periodically reads the database clock and aggregates the entire `chronel_task` table.
Scraping reads the cached values. An unavailable sample reports `NaN`.
For shared databases, enable this on one instance to avoid duplicate scans
and double counting. A producer-only instance can also collect these gauges.
