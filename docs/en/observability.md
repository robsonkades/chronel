# Monitor Chronel with Prometheus and Grafana

[Documentation](README.md) · [Português (Brasil)](../pt-BR/observability.md)

## Verify the metrics endpoint

Use Spring Boot Actuator with the Micrometer Prometheus registry and a single or primary `MeterRegistry`. Restrict
access to the management endpoints before exposing them. The [demo](demo.md#metrics) includes both dependencies.

Enable queue sampling on **one instance per shared queue**. Each sample reads the entire table. Leave
`chronel.metrics.database.enabled=false` on other replicas.

```properties
chronel.metrics.enabled=true
chronel.metrics.database.enabled=true
chronel.metrics.database.refresh-interval=30s
management.endpoints.web.exposure.include=health,metrics,prometheus
```

Submit a task, then inspect `/actuator/prometheus` on the management server. Look for
`chronel_tasks_execution_seconds_count` after the handler runs. Wait one sampling interval for `chronel_tasks_overdue`.
A missing or `NaN` sample does not mean the queue is empty. In the [H2 demo](demo.md#monitor-the-h2-queue), pause
customer 123 and check that `chronel_tasks_paused` reaches 1, then resume the customer.

## Build a dashboard

Configure Prometheus to scrape the protected endpoint and
connect [Grafana's Prometheus data source](https://grafana.com/docs/grafana/latest/datasources/prometheus/). The
examples assume a scrape job named `chronel` for a single deployment. Replace the selector with yours and filter by
environment if you share Prometheus across deployments.

**Handler attempts per second, by task and outcome.** A successful handler can still fail to commit. For confirmed
throughput, instrument the transaction or reconcile business records.

```promql
sum by (task, outcome) (
  rate(chronel_tasks_execution_seconds_count{job="chronel"}[5m])
)
```

**Mean start delay in seconds over five minutes.** A zero denominator means no observations. For a P95, enable
appropriate histogram buckets first and verify that they are exported. The mean cannot establish a percentile.

```promql
sum by (task) (rate(chronel_tasks_delay_seconds_sum{job="chronel"}[5m]))
/
sum by (task) (rate(chronel_tasks_delay_seconds_count{job="chronel"}[5m]))
```

**Recoveries per instance over 15 minutes.** Look for spikes alongside JVM pauses, restarts, JDBC waits and slower
renewals. See the [Prometheus function reference](https://prometheus.io/docs/prometheus/latest/querying/functions/) for
rate and counter handling.

```promql
sum by (instance) (increase(chronel_tasks_recovered_total{job="chronel"}[15m]))
```

Add `chronel_pool_available` by scheduler and instance, `chronel_tasks_rejected_total`, `chronel_tasks_retries_total`
and the sampled queue gauges. Compare [metric definitions](configuration.md#metrics) before aggregating. A pending task
can be scheduled in the future, while an overdue task is already eligible by time.

## Alert on persistent backlog

This [Prometheus rule](https://prometheus.io/docs/prometheus/latest/configuration/alerting_rules/) is an example.
Calibrate the threshold and duration with observed traffic and your delay target. Load it through your Prometheus rule
configuration.

```yaml
groups:
  - name: chronel
    rules:
      - alert: ChronelOverdueTasks
        expr: chronel_tasks_overdue{job="chronel"} > 100
        for: 10m
        labels:
          severity: warning
```

Check the scrape target and sampler separately. A missing series cannot fire the backlog rule. Test notification
delivery in staging with a controlled backlog, then restart processing and confirm that the alert clears. If it
persists, follow the [diagnostic guide](troubleshooting.md).
