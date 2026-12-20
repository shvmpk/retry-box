# Running RetryBox

This guide covers the local Docker Compose stack, submitting and inspecting jobs, the operator
dashboard, local development, and running the API and worker roles separately. For the project
overview, see [`README.md`](../README.md).

## Start the full stack

You need Docker. Java 21 is only needed if you run the application with Maven.

```bash
docker compose up --build -d
docker compose ps
curl -fsS http://localhost:8080/actuator/health/readiness
```

This starts seven containers:

| Service | Purpose | Address |
| --- | --- | --- |
| `dashboard` | Operator web console (nginx + React) | `http://localhost:3000` |
| `api` | HTTP API and outbox publisher | `http://localhost:8080` |
| `worker` | RabbitMQ consumer, job execution, recovery, retries, retention | no HTTP port |
| `postgres` | Jobs, attempts, events, outbox | `localhost:5432` |
| `rabbitmq` | Notifications and management UI | `localhost:5672`, UI at `http://localhost:15672` |
| `prometheus` | Metrics store, scrape config, and alert rules | `http://localhost:9090` |
| `grafana` | Provisioned operations dashboard | `http://localhost:3001` |

Swagger UI is at `http://localhost:8080/swagger-ui.html`. Metrics are at
`http://localhost:8080/actuator/prometheus`. The RabbitMQ UI uses `retrybox` / `retrybox`. The
dashboard at `http://localhost:3000` proxies the API paths from the same origin. Grafana uses
`admin` / `admin` by default (override with `GRAFANA_ADMIN_USER` and `GRAFANA_ADMIN_PASSWORD`), and
Prometheus alert state is at `http://localhost:9090/alerts`.

`worker` has no fixed container name so it can be scaled
(`docker compose up -d --scale worker=2`). Prometheus and Grafana load their configuration from
`monitoring/`. For a prepared single-host AWS deployment (EC2, ECR, Caddy, and SSM deployment over
GitHub OIDC), see [`deploy/README.md`](../deploy/README.md). That kit is not applied automatically
and its workflow is dormant until enabled.

`compose.yaml` turns on demo mode (`RETRYBOX_DEMO_ENABLED=true`) for the `demo` tenant. On first
start, the seeder adds realistic jobs through `JobService` and the real outbox, RabbitMQ, and worker
path. Demo mode is off by default and in the `prod` profile.

Follow the logs:

```bash
docker compose logs -f api worker
```

## Submit and inspect a job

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

The retry endpoint only accepts jobs in `DEAD`.

## Open the dashboard

The operator console is at `http://localhost:3000`. At startup it fetches `/api/config` for allowed
tenants, submission limits, and job-type templates. It sends the selected tenant as `X-Tenant-Id`
on tenant-scoped calls and uses `defaultTenant` (the first allowed tenant; `demo` in local Compose)
on first load. Requests for tenants outside the allowlist get `400 Bad Request`.

- **Overview** — job counts by status, age of the oldest due pending job, average attempt duration,
  retry rate, hourly activity, recent jobs, and a System card (`/api/system/status`) that reports
  the API, PostgreSQL, workers, RabbitMQ, and outbox separately.
- **Jobs** — filter by status and server-configured type, page through results, submit a job using
  server-provided templates and limits, or cancel and retry from row actions. Filters and
  pagination live in the URL.
- **Job detail** — lifecycle timestamps, payload JSON shown as text, attempt history, event
  timeline, cancellation requests, and dead-job retries. Active jobs update over SSE and fall back
  to polling if the stream is unavailable.
- **Settings** — tenant selection, refresh cadence, theme, a connection test, reset to the default
  tenant, and links to Swagger UI, metrics, and RabbitMQ management.

See [Security scope](../README.md#security-scope) for the trust boundary. For a
screenshot-by-screenshot walkthrough of every page, dialog, and control, see
[`USER_GUIDE.md`](USER_GUIDE.md).

Dashboard reads use the read-only `/api/dashboard/summary` and `/api/dashboard/activity` endpoints.
The job detail stream uses `GET /api/jobs/{id}/stream` through same-origin nginx. Browser
`EventSource` cannot send custom headers, so the stream also accepts the tenant as a validated
`tenantId` query parameter. The `X-Tenant-Id` header wins if both are present.

## Stop and clean up

```bash
# Stop the containers but keep the database and broker data.
docker compose down

# Stop and remove the containers, volumes, and all data.
# The next start begins with an empty database.
docker compose down -v
```

Use plain `down` to keep data for the next session. Use `down -v` after a demo or before a clean test
run.

## Run the application locally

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
`localhost:8080`. See [`web/README.md`](../web/README.md) for the frontend stack and scripts.

## Run as separate API and worker roles

The same artifact can be an API, a worker, or both:

| Role | Configuration | What it does |
| --- | --- | --- |
| API only | `RETRYBOX_WORKER_ENABLED=false` | HTTP, admission, outbox publishing |
| Worker only | `RETRYBOX_WORKER_ENABLED=true` and `SPRING_MAIN_WEB_APPLICATION_TYPE=none` | Consumption, execution, recovery, retry promotion, retention, outbox publishing |
| All-in-one | no overrides | Everything |

```bash
RETRYBOX_WORKER_ENABLED=false ./mvnw spring-boot:run

RETRYBOX_WORKER_ENABLED=true \
SPRING_MAIN_WEB_APPLICATION_TYPE=none \
./mvnw spring-boot:run
```
