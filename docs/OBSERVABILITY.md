# Observability

Two unauthenticated endpoints support the dashboard and operational checks:

- `GET /api/config`: deployment limits, allowed tenants, `defaultTenant`, and the job-type catalog
  with starter templates.
- `GET /api/system/status`: independent checks for PostgreSQL (`database`), unpublished outbox
  count and oldest age (`outbox`), RabbitMQ queue depths and consumer count (`broker`), and local
  worker runtime state (`worker`). In messaging mode with separate API and worker containers, the
  dashboard uses `broker.consumers` to tell whether workers are connected. In database-polling mode,
  `worker` describes only the responding process. The server caches the snapshot for
  `RETRYBOX_STATUS_CACHE_TTL` (default 3 seconds), lets concurrent callers share one probe pass, and
  reads the outbox count and oldest age in one query.

Worker instances also run a bounded retention sweep (`RETRYBOX_RETENTION_*`, hourly by default). It
deletes published outbox rows and events of terminal jobs older than the configured age. It never
deletes unpublished outbox rows, events of active jobs, jobs, or attempts.

`/actuator/health/readiness` includes both `readinessState` and `db`. Prometheus metrics are at
`/actuator/prometheus`. The most useful signals are:

- `retrybox_outbox_pending`: committed notifications not yet accepted by RabbitMQ.
- `retrybox_messaging_queue_depth{queue="retrybox.jobs.ready"}`: work waiting for consumers.
- `retrybox_messaging_queue_depth{queue="retrybox.jobs.dead"}`: broker notifications that could not
  be processed.
- `retrybox_jobs_oldest_pending_age_seconds`: age of the oldest job waiting to run.
- `retrybox_jobs_inventory{status="RUNNING"}`: jobs currently holding a lease.

If a dependency is down, the affected gauge reports `NaN` instead of failing the scrape.

## Prometheus and Grafana

`compose.yaml` starts a local monitoring stack alongside the application:

- **Prometheus** (`http://localhost:9090`) scrapes `api:8080/actuator/prometheus` every 15 seconds
  and loads alert rules from `monitoring/prometheus/rules/`. Alert state is visible at
  `http://localhost:9090/alerts`. The worker has no HTTP port in Compose, so its broker and job
  gauges are collected by scraping the API process; the broker-backed gauges are shared state.
- **Grafana** (`http://localhost:3001`, `admin` / `admin` by default) auto-provisions the
  `retrybox-prometheus` datasource and the **RetryBox Operations** dashboard (UID
  `retrybox-operations`). The dashboard shows ready and dead-letter queue depth, outbox pending,
  oldest pending job age, broker queue depths, and job inventory by status.
- **One alert:** `RetryBoxDeadLetterQueueGrowing` fires when
  `retrybox_messaging_queue_depth{queue="retrybox.jobs.dead"} > 0` for 1 minute. The alert is a
  Prometheus rule; no Alertmanager or external notification channel is configured, so check
  Prometheus `/alerts` or the dashboard. It covers broker dead letters, not application-level `DEAD`
  jobs in PostgreSQL.

![RetryBox Operations dashboard in Grafana](images/grafana-operations-dashboard.png)

*The provisioned **RetryBox Operations** dashboard with live metrics from the local Compose stack
(captured at 1440 px wide). Counts and timestamps depend on the jobs in your environment.*

The `RetryBoxDeadLetterQueueGrowing` rule was verified against the local stack: with one test
notification placed on `retrybox.jobs.dead`, the alert moved from pending to **FIRING** after one
minute.

![Prometheus showing RetryBoxDeadLetterQueueGrowing firing](images/prometheus-dlq-alert-firing.png)

The provisioning files live under `monitoring/prometheus/` and `monitoring/grafana/`. See
[`RUNBOOK.md`](RUNBOOK.md) for stuck jobs, queue backlogs, and DLQ growth, and
[`DESIGN.md`](DESIGN.md#20-operational-notes) for design notes.
