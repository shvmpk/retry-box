# RetryBox

[![CI](https://github.com/shvmpk/retry-box/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/shvmpk/retry-box/actions/workflows/ci.yml)
[![Java 21](https://img.shields.io/badge/Java-21-orange?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot 4.2](https://img.shields.io/badge/Spring_Boot-4.2-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![React 19](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)](https://react.dev/)
[![License: MIT](https://img.shields.io/github/license/shvmpk/retry-box?color=yellow)](LICENSE)

**Background job system built with Java 21, Spring Boot 4.2, PostgreSQL, RabbitMQ, and React.**  
**Accepts jobs over HTTP, retries failures with backoff, recovers work from crashed workers, and ships with Prometheus/Grafana monitoring.**

RetryBox is a background job system built with Java 21 and Spring Boot 4.2. Clients submit jobs over
HTTP. RetryBox stores them in PostgreSQL, runs them in workers, retries failures, and keeps a full
history. RabbitMQ can wake workers up quickly, but PostgreSQL is always the source of truth: if the
broker is lost, accepted work is not.

**Delivery promise:** RetryBox runs jobs **at least once**. A job can run again after a worker crash,
a lease timeout, or a duplicate notification. Handlers must be safe to run more than once
(idempotent). Use the job id as the idempotency key for emails, payments, webhooks, and other
external side effects.

## Why it exists

Applications often need to do work outside the request/response cycle: send a welcome email, build
a report, process an upload, or call an outside API. Doing that work during the request makes
responses slow. Running it in a plain background thread loses it when the process restarts.

RetryBox handles the hard parts:

- **Jobs are saved before they are accepted.** The API commits the job to PostgreSQL before it
  returns.
- **Failures are retried safely.** Temporary failures retry with exponential backoff and jitter.
  Permanent failures or exhausted retries move to `DEAD` for inspection.
- **Two workers cannot own the same job.** Claiming is atomic. Each claim has a lease and a claim
  generation, so a worker that loses ownership cannot commit a late result.
- **Work survives crashes.** If a worker dies, another worker takes over after the lease expires.
- **Workers and APIs scale separately.** Run many API and worker instances against one database and
  one broker, or run everything in one process.
- **Client retries are safe.** An `Idempotency-Key` returns the original job instead of creating a
  duplicate.
- **Tenants are isolated.** Tenant-scoped queries require `X-Tenant-Id` and stay inside one tenant.
  Each tenant also has a limit on pending work.
- **Operations are built in.** Metrics, readiness probes, a cached `/api/system/status` endpoint,
  bounded automatic retention cleanup, job events, and attempt history are included.
- **Operators get a console.** A React dashboard shows tenant inventory, backlog age, hourly
  activity, recent jobs, and full job history. It can submit, cancel, and retry jobs, and updates
  active job detail over SSE with a polling fallback.

## Security scope

v1 is an internal operator console and API, not an internet-facing multi-tenant service. There is no
user authentication or role-based access control. `X-Tenant-Id` is a routing and isolation boundary,
not authorization. Anyone who can reach the API can choose any allowed tenant. The dashboard,
`/api/config`, `/api/system/status`, Actuator, and Swagger UI are unauthenticated.

In production, put RetryBox behind an authenticating gateway that verifies the caller, overwrites
`X-Tenant-Id` with the authenticated tenant, and limits operational endpoints to trusted operators.
Demo mode is off by default and in the `prod` profile, and startup fails if demo mode is enabled with
the `prod` profile active.

## How it works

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
   the broker confirms it. If the broker is down, the row stays queued and is retried later.
3. A worker claims that exact job with an atomic update (`FOR UPDATE SKIP LOCKED`). The claim sets
   a lease and increments a claim generation.
4. The handler runs. A heartbeat renews the lease. A result is accepted only if the job id, worker
   id, claim generation, and `RUNNING` status still match. A late result from an old worker is
   rejected as stale.
5. If the worker crashes, the lease expires. Another worker recovers the job and publishes it
   again.

```text
PENDING ──> RUNNING ──> COMPLETED
              │
              ├──> RETRY_WAIT ──> PENDING
              └──> DEAD

PENDING or RETRY_WAIT ──> CANCELLED
RUNNING ──> CANCELLED (cooperative; the handler is interrupted)
```

With messaging on (the default), RabbitMQ provides low-latency dispatch. With
`RETRYBOX_MESSAGING_ENABLED=false`, workers poll PostgreSQL directly and claim due jobs in priority
order. See [Priority and ordering](docs/CONFIGURATION.md#priority-and-ordering) for the trade-off.

The built-in handlers validate payloads and represent integration boundaries; they do not send real
emails or write real reports or files. Replace them with your own `JobHandler` beans that call your
providers, and make those calls idempotent by job id.

Inside the code:

| Area | What it does |
| --- | --- |
| `api` | HTTP endpoints, tenant header, idempotency, RFC 9457 errors, SSE job streams |
| `job` | Domain, state machine, application services, repository interfaces |
| `execution` | Handler contract, execution policy hook, dispatcher, worker pool, outcome recording |
| `retry` / `recovery` | Backoff and promotion, lease heartbeat and expired-lease sweep |
| `outbox` / `messaging` | Reliable publication, RabbitMQ topology, consumption, delivery metrics |
| `maintenance` | Bounded retention cleanup |
| `persistence` | SQL and row mapping |
| `observability` / `platform` / `config` | Metrics, system status, JSON handling, settings, OpenAPI |
| `demo` | Opt-in demo seeder, disabled by default |

## Quick start

You need Docker. Java 21 is only needed if you run the application with Maven.

```bash
docker compose up --build -d
docker compose ps
curl -fsS http://localhost:8080/actuator/health/readiness
```

Compose starts the operator dashboard, API, worker, PostgreSQL, RabbitMQ, Prometheus, and Grafana:

| Service | Address |
| --- | --- |
| Operator dashboard | `http://localhost:3000` |
| API and Swagger UI | `http://localhost:8080`, `http://localhost:8080/swagger-ui.html` |
| Prometheus and Grafana | `http://localhost:9090`, `http://localhost:3001` (`admin` / `admin`) |
| RabbitMQ management | `http://localhost:15672` (`retrybox` / `retrybox`) |

`compose.yaml` turns on demo mode (`RETRYBOX_DEMO_ENABLED=true`) for the `demo` tenant so the
dashboard is populated through the real service, outbox, RabbitMQ, and worker path on first start.
Demo mode is off by default and in the `prod` profile.

See [`docs/RUNNING.md`](docs/RUNNING.md) for the full service table, submitting and inspecting a
job, the dashboard walkthrough, stopping and cleaning up, local development, and running the API
and worker roles separately. For a prepared single-host AWS deployment kit (not applied
automatically), see [`deploy/README.md`](deploy/README.md).

## What happens when something fails

| Situation | What RetryBox does |
| --- | --- |
| Broker is unavailable | Keeps outbox rows pending and retries; accepted jobs are not lost |
| Worker crashes mid-job | The lease expires and another worker recovers the job |
| Handler throws a temporary error | Records the attempt, moves to `RETRY_WAIT`, and promotes it when due |
| Handler throws a permanent error | Records the attempt and moves the job to `DEAD` |
| A duplicate notification arrives | The atomic claim fails, so no second attempt starts |
| A notification is malformed or points to an unknown job | Discarded to the broker dead-letter queue |
| A worker loses its lease | Handler is interrupted; a late result is rejected as stale |
| Database is unavailable | The API returns `503`; retries and recovery resume when it returns |

The broker dead-letter queue (`retrybox.jobs.dead`) is separate from application-level `DEAD` jobs in
PostgreSQL. The first holds notifications that could not be processed. The second holds jobs that
failed for good. See [`docs/RUNBOOK.md`](docs/RUNBOOK.md) for recovery steps.

## Trade-offs and non-goals

- **At least once, never exactly once.** Handlers must be idempotent by job id.
- **No authentication in v1.** Deploy behind an authenticating gateway; see
  [Security scope](#security-scope).
- **FIFO broker delivery.** Priority only affects claim order in PostgreSQL polling mode; concurrent
  worker lanes can still finish out of order.
- **Bounded retention, not an archive.** Published outbox rows and old events of terminal jobs are
  deleted after the retention window. Jobs and attempts are kept for inspection.
- **Modular monolith, single-region deployment.** There is no tracing stack, workflow engine, or
  multi-region claim. The trade-offs and rejected alternatives are recorded in
  [`docs/DESIGN_DECISIONS.md`](docs/DESIGN_DECISIONS.md).

## Documentation

- [`docs/RUNNING.md`](docs/RUNNING.md) — Docker Compose stack, job submission, dashboard, local
  development, and separate API/worker roles.
- [`docs/CONFIGURATION.md`](docs/CONFIGURATION.md) — environment variables, retry and retention
  settings, profiles, and priority/ordering.
- [`docs/OBSERVABILITY.md`](docs/OBSERVABILITY.md) — system status, metrics, Prometheus, Grafana, and
  the dead-letter queue alert.
- [`docs/RUNBOOK.md`](docs/RUNBOOK.md) — recovery procedures for stuck jobs, queue backlogs, and
  dead-letter queue growth.
- [`docs/INCIDENT_REPORT.md`](docs/INCIDENT_REPORT.md) — recorded local worker-kill failure drill.
- [`docs/TESTING.md`](docs/TESTING.md) — backend and dashboard tests, CI, and k6 load testing.
- [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md) — illustrated walkthrough of every dashboard page,
  dialog, control, status, and error state, with screenshots in `docs/images/`.
- [`docs/DESIGN_DECISIONS.md`](docs/DESIGN_DECISIONS.md) — decisions, trade-offs, and rejected
  alternatives in plain English.
- [`docs/DESIGN.md`](docs/DESIGN.md) — full design, schema, lifecycle, failure behavior, and
  operational notes.
- [`deploy/README.md`](deploy/README.md) — prepared (not yet applied) single-host AWS deployment kit
  with Terraform, production Compose/Caddy, and the dormant manual/OIDC deployment workflow.

## License

RetryBox is released under the [MIT License](LICENSE).
