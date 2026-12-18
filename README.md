# RetryBox

RetryBox is a background job system built with Java 21 and Spring Boot 4.2. Clients submit jobs over
HTTP. RetryBox stores them in PostgreSQL, runs them in workers, retries failures, and keeps a full
history. RabbitMQ is only a wake-up signal; PostgreSQL is the source of truth.

**Delivery promise:** RetryBox runs jobs **at least once**. A job may run again after a crash, lease
timeout, or duplicate message. Handlers must be idempotent, so running the same job twice is safe. Use
the job id as the idempotency key for emails, payments, webhooks, and other external side effects.

## Why it matters

Applications often need to do work outside the request/response cycle: send a welcome email, generate
a report, process an upload, or call a third-party API. Doing that work inline makes requests slow.
Running it in a plain background thread loses it when the process restarts.

RetryBox handles the hard parts:

- **Durable acceptance.** The API commits a job to PostgreSQL before it returns.
- **Safe retries.** Transient failures retry with exponential backoff and jitter; permanent failures
  move to `DEAD` for inspection.
- **No double ownership.** Claiming is atomic, and leases plus claim generations stop two workers
  from running or committing the same job.
- **Crash recovery.** If a worker dies, another worker takes over when its lease expires.
- **Horizontal scaling.** Run many API and worker instances against one database and one broker.
- **Safe client retries.** `Idempotency-Key` returns the original job instead of creating a duplicate.
- **Tenant isolation.** Every query is scoped by `X-Tenant-Id`, with a limit on pending work.
- **Operability.** Metrics, readiness probes, cached `/api/system/status`, bounded automatic
  retention cleanup, job events, and attempt history are built in.
- **Operator dashboard.** A React console shows tenant inventory, backlog age, hourly activity,
  recent jobs, and full lifecycle detail with submit, cancel, retry, and live job updates over SSE
  with a polling fallback.

## Security scope

v1 is an internal operator console and API, not an internet-facing multi-tenant service. There is no
user authentication or RBAC: `X-Tenant-Id` is a routing and isolation boundary, not authorization,
and `/api/config`, `/api/system/status`, Actuator, Swagger UI, and the dashboard are unauthenticated.

A production deployment must sit behind an authenticating gateway that verifies the principal,
overwrites `X-Tenant-Id` with the authenticated tenant, and restricts operational endpoints to
trusted operators. Demo mode is opt-in, disabled by default and in the `prod` profile, and startup
validation rejects demo mode when the `prod` profile is active.

## Architecture

```text
                         HTTP                         SQL
Client ───────────────────────> API ───────────────────────> PostgreSQL
                                  │                          jobs
                                  │                          attempts
                                  │                          events
                                  │                          outbox
                                  │                             ^
                                  │ outbox publisher            │
                                  v                             │ claim / complete / retry
                               RabbitMQ ──────> Worker ─────────┘
                              (ready queue)     (handlers)
```

1. The API writes the job, its first event, and an outbox row in one PostgreSQL transaction.
2. The outbox publisher sends the notification to RabbitMQ and marks the row published only after
   the broker confirms it. If the broker is down, the row stays and is retried later.
3. A worker claims that exact job with an atomic `FOR UPDATE SKIP LOCKED` update. The claim creates a
   lease and increments a claim generation.
4. The handler runs. A heartbeat renews the lease, and the result must match the job id, worker id,
   claim generation, and `RUNNING` status. A late result from an old worker is rejected as stale.
5. If the worker crashes, the lease expires. Another worker recovers the job and publishes it again.

```text
PENDING ──> RUNNING ──> COMPLETED
              │
              ├──> RETRY_WAIT ──> PENDING
              └──> DEAD

PENDING or RETRY_WAIT ──> CANCELLED
RUNNING ──> CANCELLED (cooperative; the handler is interrupted)
```

With messaging on (the default), RabbitMQ provides low-latency dispatch. With
`RETRYBOX_MESSAGING_ENABLED=false`, workers poll PostgreSQL directly. Database polling also gives
strict priority ordering.

Inside the code:

| Area | Responsibility |
| --- | --- |
| `api` | HTTP endpoints, tenant header, idempotency, RFC 9457 errors |
| `job` | Domain, state machine, application services, repository port |
| `execution` | Handler contract, worker pool, dispatcher, outcome recording |
| `retry` / `recovery` | Backoff and promotion, lease heartbeat and expired-lease sweep |
| `outbox` / `messaging` | Reliable publication, RabbitMQ topology, consumption, metrics |
| `persistence` | SQL and row mapping |
| `observability` / `platform` / `config` | Metrics, JSON handling, settings, OpenAPI |

## Run it with Docker

You need Docker. Java 21 is only needed if you run the application with Maven.

### Start the full stack

```bash
docker compose up --build -d
docker compose ps
curl -fsS http://localhost:8080/actuator/health/readiness
```

This starts five containers:

| Service | Purpose | Address |
| --- | --- | --- |
| `dashboard` | Operator web console (nginx + React) | `http://localhost:3000` |
| `api` | HTTP API and outbox publisher | `http://localhost:8080` |
| `worker` | RabbitMQ consumer and job execution | no HTTP port |
| `postgres` | Jobs, attempts, events, outbox | `localhost:5432` |
| `rabbitmq` | Notifications and management UI | `localhost:5672`, UI at `http://localhost:15672` |

Swagger UI is at `http://localhost:8080/swagger-ui.html`. Metrics are at
`http://localhost:8080/actuator/prometheus`. The RabbitMQ UI uses `retrybox` / `retrybox`.
The dashboard at `http://localhost:3000` proxies those same paths to the API.

`compose.yaml` enables demo mode (`RETRYBOX_DEMO_ENABLED=true`) for the `demo` tenant so the stack
populates realistic scenarios on first start through `JobService` and the real outbox, RabbitMQ,
and worker execution path. Demo mode is off by default and in the `prod` profile.

Follow the logs:

```bash
docker compose logs -f api worker
```

### Submit and inspect a job

```bash
curl -sS -X POST http://localhost:8080/api/jobs \
  -H 'Content-Type: application/json' \
  -H 'X-Tenant-Id: demo' \
  -H 'Idempotency-Key: welcome-email-42' \
  -d '{
    "type": "EMAIL_NOTIFICATION",
    "payload": {"recipient": "user@example.com", "subject": "Welcome"}
  }'
```

Use the returned job id to inspect, cancel, or retry:

```bash
curl -sS http://localhost:8080/api/jobs/<job-id> -H 'X-Tenant-Id: demo'
curl -sS http://localhost:8080/api/jobs/<job-id>/attempts -H 'X-Tenant-Id: demo'
curl -sS -X POST http://localhost:8080/api/jobs/<job-id>/cancel -H 'X-Tenant-Id: demo'
curl -sS -X POST http://localhost:8080/api/jobs/<job-id>/retry -H 'X-Tenant-Id: demo'
```

The retry endpoint is for jobs that reached `DEAD`.

### Open the dashboard

The operator console is at `http://localhost:3000`. At startup it fetches `/api/config` for
configured tenants, submission limits, and job-type templates, then scopes requests to an enabled
tenant (defaulting to the first configured tenant, `demo` in local Compose) sent as `X-Tenant-Id`.
Requests for unconfigured tenants are rejected with `400 Bad Request`:

- **Overview** — job counts by status, the age of the oldest due pending job, average attempt
  duration, retry rate, hourly activity, recent jobs, and the System card (`/api/system/status`)
  reporting API, PostgreSQL, worker, RabbitMQ broker, and outbox status separately.
- **Jobs** — filter by status and server-configured type, page through results, submit a job using
  server-provided templates and limits, or cancel and retry from row actions. Filters and
  pagination live in the URL.
- **Job detail** — lifecycle timestamps, inert payload JSON, attempt history, event timeline,
  cancellation requests, and dead-job retries. Active jobs update live over SSE and fall back to
  polling if the stream is unavailable.
- **Settings** — allowed tenant selection, refresh cadence, theme, a connection check, reset to the
  deployment default tenant, and links to Swagger UI, metrics, and RabbitMQ management.

See [Security scope](#security-scope) for the trust boundary. For a screenshot-by-screenshot
walkthrough of every page, dialog, and control, see [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md).

Dashboard reads use the read-only `/api/dashboard/summary` and `/api/dashboard/activity` endpoints.
The job detail stream uses `GET /api/jobs/{id}/stream` over same-origin nginx; because `EventSource`
cannot send custom headers, it passes the tenant as a validated `tenantId` query parameter.

### Stop and clean up

```bash
# Stop the containers but keep the database and broker data.
docker compose down

# Stop and remove the containers, volumes, and all data.
# The next start begins with an empty database.
docker compose down -v
```

Use plain `down` to keep data for the next session. Use `down -v` after a demo or before a clean test
run.

### Run the application locally

Start only the infrastructure, then run the app on the host:

```bash
docker compose up -d postgres rabbitmq
./mvnw spring-boot:run

# When finished
docker compose down -v
```

The application runs at `http://localhost:8080` and uses the containers for PostgreSQL and RabbitMQ.

To work on the dashboard, keep the API running and start the Vite dev server:

```bash
cd web
npm ci
npm run dev
```

Vite serves the console at `http://localhost:5173` and proxies `/api` and `/actuator` to
`localhost:8080`. See [`web/README.md`](web/README.md) for the frontend stack and scripts.

### Run as separate API and worker roles

The same artifact can be an API, a worker, or both:

| Role | Configuration | What it does |
| --- | --- | --- |
| API only | `RETRYBOX_WORKER_ENABLED=false` | HTTP, admission, outbox publishing |
| Worker only | `RETRYBOX_WORKER_ENABLED=true` and `SPRING_MAIN_WEB_APPLICATION_TYPE=none` | Consumption, execution, recovery, retry promotion, outbox publishing |
| All-in-one | no overrides | Everything |

```bash
RETRYBOX_WORKER_ENABLED=false ./mvnw spring-boot:run

RETRYBOX_WORKER_ENABLED=true \
SPRING_MAIN_WEB_APPLICATION_TYPE=none \
./mvnw spring-boot:run
```

## Failure behavior

| Situation | What RetryBox does |
| --- | --- |
| Broker is unavailable | Keeps outbox rows pending and retries; accepted jobs are not lost |
| Worker crashes mid-job | The lease expires and another worker recovers the job |
| Handler throws a transient error | Records the attempt, moves to `RETRY_WAIT`, and promotes it when due |
| Handler throws a permanent error | Records the attempt and moves the job to `DEAD` |
| Duplicate notification arrives | The atomic claim fails, so no second attempt starts |
| Malformed or unknown notification | Discarded to the broker dead-letter queue |
| Worker loses its lease | Interrupted; a late result is fenced out and recorded as stale |
| Database is unavailable | The API returns an error; retries and recovery resume when it returns |

The broker dead-letter queue (`retrybox.jobs.dead`) is separate from application-level `DEAD` jobs in
PostgreSQL. The first holds undeliverable notifications; the second holds jobs that failed for good.

## Priority and ordering

Every job has a priority from 0 to 1000, where a lower number runs first. Database-polling mode orders
claims by priority, due time, and creation time. Messaging mode uses one FIFO ready queue, so priority
does not reorder broker deliveries. This is a deliberate trade-off: it is fair and avoids starving
low-priority work. Use `RETRYBOX_MESSAGING_ENABLED=false` if you need strict priority order. Multiple
worker threads mean execution order is never guaranteed.

## Configuration

Every setting can be overridden with an environment variable. The most important ones:

| Variable | Default | Purpose |
| --- | --- | --- |
| `RETRYBOX_DB_URL` | `jdbc:postgresql://localhost:5432/retrybox` | PostgreSQL JDBC URL |
| `RETRYBOX_DB_USER` / `RETRYBOX_DB_PASSWORD` | `retrybox` | Database credentials |
| `RETRYBOX_RABBIT_HOST` / `RETRYBOX_RABBIT_PORT` | `localhost` / `5672` | RabbitMQ endpoint |
| `RETRYBOX_RABBIT_USER` / `RETRYBOX_RABBIT_PASSWORD` | `retrybox` | RabbitMQ credentials |
| `RETRYBOX_MESSAGING_ENABLED` | `true` | RabbitMQ publishing and consumption |
| `RETRYBOX_WORKER_ENABLED` | `true` | Job claiming and execution |
| `RETRYBOX_WORKER_CONCURRENCY` | `4` | Handlers that can run at once |
| `RETRYBOX_WORKER_QUEUE_CAPACITY` | `4` | Extra claimed jobs waiting for a thread; `0` is direct handoff |
| `RETRYBOX_ALLOWED_TENANTS` | `demo` | Comma-separated tenant allowlist; the first entry is the dashboard default |
| `RETRYBOX_DEMO_ENABLED` | `false` | Opt-in demo seeder and payload simulator (`true` in `compose.yaml`, `false` in `prod`) |
| `RETRYBOX_DEMO_TENANT` | `demo` | Tenant used by the demo seeder (must be in `RETRYBOX_ALLOWED_TENANTS` when demo mode is on) |
| `RETRYBOX_STATUS_CACHE_TTL` | `3s` | Server-side cache for `/api/system/status`; `0s` disables caching |
| `RETRYBOX_RETENTION_ENABLED` | `true` | Bounded cleanup of aged outbox rows and terminal job events |
| `RETRYBOX_HTTP_PORT` | `8080` | HTTP port |

The AMQP 1.0 client uses `spring.amqp.rabbitmq.*` internally, not the older `spring.rabbitmq.*` keys.
Startup rejects unsafe timing combinations, such as a heartbeat longer than the lease, and rejects
demo mode when the `prod` profile is active. Retention defaults to 30 days for both published outbox
rows and events of terminal jobs, swept hourly in batches of 1,000 with a cap of 10 batches per table
per run; see `src/main/resources/application.yml` for the complete list and retention overrides.

Retry policy is global by default and can be overridden per job type under `retrybox.retry.policies`.
Each policy can set `initial-delay`, `max-delay`, `multiplier`, `jitter`, and `default-max-attempts`.
Omitted fields inherit the global values. The defaults use a longer budget for emails, a shorter one
for reports, and a middle one for file processing.

Run with the `prod` profile to disable Swagger UI and write ECS JSON logs:

```bash
SPRING_PROFILES_ACTIVE=prod ./mvnw spring-boot:run
```

## Observability

Two unauthenticated endpoints support the dashboard and operational checks:

- `GET /api/config`: deployment limits, allowed tenants, `defaultTenant`, and the job-type catalog
  with starter templates.
- `GET /api/system/status`: independent probes for PostgreSQL (`database`), outbox pending count and
  oldest age (`outbox`), RabbitMQ queue depths and consumer count (`broker`), and local worker
  runtime state (`worker`). In messaging mode with separate API and worker containers, the dashboard
  uses `broker.consumers` to tell whether workers are connected; in database-polling mode, `worker`
  reflects only the local API process. The server caches the snapshot for
  `RETRYBOX_STATUS_CACHE_TTL` (default 3 seconds) and reads the outbox count and oldest age in one
  query, so multiple open dashboard tabs share probes instead of repeating them on every poll.

Worker instances also run a bounded retention sweep (`RETRYBOX_RETENTION_*`, hourly by default). It
deletes published outbox rows and events of terminal jobs older than the configured age; it never
deletes unpublished outbox rows, events of active jobs, jobs, or attempts.

`/actuator/health/readiness` includes both `readinessState` and `db`. Prometheus metrics are at
`/actuator/prometheus`. The most useful signals are:

- `retrybox_outbox_pending`: committed notifications not yet accepted by RabbitMQ.
- `retrybox_messaging_queue_depth{queue="retrybox.jobs.ready"}`: work waiting for consumers.
- `retrybox_jobs_oldest_pending_age_seconds`: age of the oldest job waiting to run.
- `retrybox_jobs_inventory{status="RUNNING"}`: jobs currently holding a lease.

If a dependency is down, the affected gauge reports `NaN` instead of failing the scrape. The runbook
for broker restarts, worker loss, and dead-letter recovery is in
[`docs/DESIGN.md`](docs/DESIGN.md#20-operational-notes).

## Tests, CI, and load testing

```bash
./mvnw verify
```

This runs unit tests, PostgreSQL- and RabbitMQ-backed integration tests through Testcontainers,
multi-worker tests, broker restart and worker-loss recovery, graceful shutdown, database outage
recovery, process restart, retention cleanup, a 200-job burst, ArchUnit rules, JaCoCo, and Spotless.
Testcontainers needs Docker. Format the code with `./mvnw spotless:apply`.

GitHub Actions runs `./mvnw verify` on every push to `main` and every pull request, lints and tests
the dashboard, then validates the Compose file and builds both images. See
[`.github/workflows/ci.yml`](.github/workflows/ci.yml).

The dashboard has its own gates:

```bash
cd web
npm ci
npm run lint
npm run typecheck
npm test
npm run build
```

### k6 load test

The k6 scenario in [`load/k6/job-load.js`](load/k6/job-load.js) submits jobs and polls until they
finish, using the same HTTP path as a real client.

```bash
docker compose up --build -d
TENANT=demo k6 run load/k6/job-load.js

TENANT=demo VUS=50 DURATION=30s k6 run load/k6/job-load.js

docker compose down -v
```

Set `VUS`, `DURATION`, `BASE_URL`, or `TENANT` to change the run (`TENANT` defaults to `k6-load` in
the script, so pass `TENANT=demo` or add `k6-load` to `RETRYBOX_ALLOWED_TENANTS` when targeting the
default Compose stack). The scenario fails if more than 1% of checks fail, submission p95 exceeds
1 second, or completion p95 exceeds 15 seconds.

Example runs on a local Apple Silicon host:

| VUs | Jobs completed | Throughput | Submission p95 | Completion p95 |
| --- | --- | --- | --- | --- |
| 20 | 1,109 in 30 s | 36.5 jobs/s | 24 ms | 528 ms |
| 50 | 2,652 in 30 s | 86.8 jobs/s | 25 ms | 531 ms |

These numbers show behavior, not a capacity guarantee.

## Trade-offs and non-goals

- **At least once, never exactly once.** Handlers must be idempotent by job id.
- **No authentication in v1.** Deploy behind an authenticating gateway; see
  [Security scope](#security-scope).
- **FIFO broker delivery.** Strict priority ordering is available only in PostgreSQL polling mode.
- **Bounded retention, not an archive.** Published outbox rows and old events of terminal jobs are
  deleted after the retention window; jobs and attempts are retained for inspection.
- **Modular monolith, single-region deployment.** No tracing stack, workflow engine, or
  multi-region claim is made. The trade-offs and rejected alternatives are recorded in
  [`docs/DESIGN_DECISIONS.md`](docs/DESIGN_DECISIONS.md).

## Documentation

- [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md) — illustrated walkthrough of every dashboard page,
  dialog, control, status, and error state, with real screenshots in `docs/images/`.
- [`docs/DESIGN_DECISIONS.md`](docs/DESIGN_DECISIONS.md) — decisions, trade-offs, and rejected
  alternatives in plain English.
- [`docs/DESIGN.md`](docs/DESIGN.md) — the full design, schema, lifecycle, failure behavior, and
  operational runbook.
