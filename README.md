# RetryBox

RetryBox is a reliable background job processing engine built on Java 21, Spring Boot 4, PostgreSQL,
and RabbitMQ. Jobs are persisted in PostgreSQL, claimed with `FOR UPDATE SKIP LOCKED`, executed by
lease-fenced workers, and retried with exponential backoff. A transactional outbox hands committed
work to RabbitMQ so independent worker instances can react immediately without polling the database.
The service exposes a tenant-scoped HTTP API for submission, inspection, cancellation, and manual
recovery of dead jobs.

The delivery contract is **at-least-once execution with idempotent handlers**. An attempt may be
executed again after a worker crash, lease expiry, or ambiguous completion, and RabbitMQ may deliver
the same notification more than once, so side effects must be keyed by job id.

## Quick start

Requirements: Java 21, Docker, and the Maven wrapper.

Run the whole stack, including one API instance and one worker instance, from the container image:

```bash
docker compose up --build -d
```

The API is available at `http://localhost:8080`, Swagger UI at
`http://localhost:8080/swagger-ui.html`, health probes under `/actuator/health`, and the RabbitMQ
management UI at `http://localhost:15672` (credentials `retrybox` / `retrybox`).

For local development, run only the infrastructure in containers and the application on the host:

```bash
docker compose up -d postgres rabbitmq
./mvnw spring-boot:run
```

The container mode builds and runs the image tagged `retrybox:local`. The API container runs with
`RETRYBOX_WORKER_ENABLED=false`; the worker container disables the HTTP server and consumes
notifications. Both roles run the outbox publisher.

Submit a job:

```bash
curl -sS -X POST http://localhost:8080/api/jobs \
  -H 'Content-Type: application/json' \
  -H 'X-Tenant-Id: tenant-a' \
  -H 'Idempotency-Key: welcome-email-42' \
  -d '{
    "type": "EMAIL_NOTIFICATION",
    "payload": {"recipient": "user@example.com", "subject": "Welcome"}
  }'
```

Inspect it:

```bash
curl -sS http://localhost:8080/api/jobs/<job-id> -H 'X-Tenant-Id: tenant-a'
```

## Runtime roles

The same artifact can run as an API instance, a worker instance, or both:

| Role | Configuration | Responsibilities |
| --- | --- | --- |
| API | `RETRYBOX_WORKER_ENABLED=false` | HTTP API, admission, outbox publishing |
| Worker | `RETRYBOX_WORKER_ENABLED=true` with `SPRING_MAIN_WEB_APPLICATION_TYPE=none` | RabbitMQ consumption, job execution, lease recovery, retry promotion, outbox publishing |
| All-in-one (default) | no overrides | Both sets of responsibilities |

```bash
# API-only instance
RETRYBOX_WORKER_ENABLED=false ./mvnw spring-boot:run

# Worker-only instance without an HTTP server
SPRING_MAIN_WEB_APPLICATION_TYPE=none ./mvnw spring-boot:run
```

Every role runs the outbox publisher while messaging is enabled: an API-only instance must publish
jobs it accepts, and a worker must publish notifications produced by retry promotion and lease
recovery. PostgreSQL remains the system of record in every role; RabbitMQ is only a transport.

## Messaging

Messaging is enabled by default. The topology is deliberately small:

- durable direct exchange `retrybox.jobs` with routing key `job.ready`
- durable quorum queue `retrybox.jobs.ready`, consumed with manual settlement and bounded credits
- durable quorum dead-letter exchange `retrybox.jobs.dlx` and queue `retrybox.jobs.dead`

Consumers acknowledge a notification only after the attempt outcome is recorded in PostgreSQL. If
another worker already owns or completed the job, the notification is treated as a duplicate and
acknowledged without a second attempt. Malformed notifications and notifications for unknown jobs are
discarded to the dead-letter queue.

Transport failures (for example, the database being briefly unavailable) use broker-side delayed
redelivery rather than a tight requeue loop. After the configured delivery budget the message is
discarded to the dead-letter queue; lease recovery remains the final safety net. A failed job
execution is not a transport failure: the attempt and next job state are committed first, and the
notification is acknowledged normally. The PostgreSQL-backed retry scheduler is still the only
application-level retry scheduler.

## Priority and ordering

Every job carries a priority (0–1000, lower runs first). With messaging disabled, the database claim
query orders by priority, then due time, then creation time. With messaging enabled, notifications
are delivered through one FIFO ready queue, so priority metadata does not reorder broker deliveries.
This is a deliberate trade-off: strict priority bands can starve lower-priority work, and the Stage 2
topology favors predictable, fair FIFO delivery. Deployments that require strict priority ordering
should run workers in database-polling mode (`RETRYBOX_MESSAGING_ENABLED=false`). Multiple worker
threads mean execution order is not guaranteed even for equal priorities in either mode. See
[`docs/design.md`](docs/design.md#61-priority-and-ordering) for the full rationale.

## Observability and operations

Prometheus metrics are exposed at `/actuator/prometheus`. Prometheus renders Micrometer names with
underscores; the table uses the scrape names. The most useful operational signals are:

| Metric | Meaning |
| --- | --- |
| `retrybox_outbox_pending` | Committed notifications not yet accepted by RabbitMQ |
| `retrybox_messaging_queue_depth{queue="retrybox.jobs.ready"}` | Work waiting for consumers |
| `retrybox_messaging_queue_depth{queue="retrybox.jobs.dead"}` | Notifications rejected by consumers |
| `retrybox_jobs_oldest_pending_age_seconds` | Age of the oldest job waiting to run |
| `retrybox_jobs_inventory{status="RUNNING"}` | Executions currently holding a lease |

Queue depth is read from the broker's AMQP management extension at scrape time; the outbox gauge is
read from PostgreSQL. If a dependency is unavailable, the affected gauge reports `NaN` rather than
failing the scrape. The operational runbook covering broker restarts, worker loss, dead-letter
recovery, and outbox retention lives in
[`docs/design.md`](docs/design.md#20-operational-notes).

## Configuration

Every runtime setting has an environment variable override. The most important ones:

| Variable | Default | Purpose |
| --- | --- | --- |
| `RETRYBOX_DB_URL` | `jdbc:postgresql://localhost:5432/retrybox` | JDBC URL |
| `RETRYBOX_DB_USER` / `RETRYBOX_DB_PASSWORD` | `retrybox` | Database credentials |
| `RETRYBOX_RABBIT_HOST` / `RETRYBOX_RABBIT_PORT` | `localhost` / `5672` | RabbitMQ AMQP endpoint |
| `RETRYBOX_RABBIT_USER` / `RETRYBOX_RABBIT_PASSWORD` | `retrybox` | RabbitMQ credentials |
| `RETRYBOX_MESSAGING_ENABLED` | `true` | Outbox publishing and RabbitMQ consumption |
| `RETRYBOX_MESSAGING_PREFETCH` | `16` | Initial consumer credits per consumer |
| `RETRYBOX_WORKER_ENABLED` | `true` | Run the claiming/execution runtime |
| `RETRYBOX_WORKER_CONCURRENCY` | `4` | Concurrent handler executions |
| `RETRYBOX_WORKER_QUEUE_CAPACITY` | `4` | Additional claimed jobs waiting for a worker; `0` uses direct handoff |
| `RETRYBOX_HTTP_PORT` | `8080` | HTTP port |

The AMQP 1.0 client reads `spring.amqp.rabbitmq.*`; the older `spring.rabbitmq.*` keys are not used.
Timing relationships are enforced at startup: the heartbeat interval must be shorter than the lease
duration, the poll interval must be shorter than the lease, the publisher lease must exceed the
publish-confirm timeout, and retry delays must be ordered. See
`src/main/resources/application.yml` for the complete set.

Retry policy is global by default and can be overridden per job type under
`retrybox.retry.policies`. Each entry may set `initial-delay`, `max-delay`, `multiplier`, `jitter`,
and `default-max-attempts`; omitted fields inherit the global values. `default-max-attempts` applies
when a submission does not specify `maxAttempts`. The defaults in `application.yml` use a longer
budget for `EMAIL_NOTIFICATION` (8 attempts, 5 s initial delay), a shorter one for
`REPORT_GENERATION` (3 attempts, 30 s initial delay), and a middle one for `FILE_PROCESSING`
(5 attempts, 10 s initial delay).

With messaging disabled, workers fall back to the Stage 1 database polling loop and no outbox
publisher or RabbitMQ listener is created. This mode is used by tests that do not start a broker.

Run with the `prod` profile to disable Swagger UI and switch console logging to ECS JSON:

```bash
SPRING_PROFILES_ACTIVE=prod ./mvnw spring-boot:run
```

## Quality gates

```bash
./mvnw verify
```

`verify` runs unit tests, PostgreSQL- and RabbitMQ-backed integration tests through Testcontainers
(`postgres:19-alpine3.25` and `rabbitmq:4.4.1-management-alpine`), multi-worker messaging coverage,
broker restart, worker-loss and graceful-shutdown recovery, database outage recovery, process restart,
a 200-job concurrent load burst, ArchUnit boundary rules, JaCoCo reporting, and a Spotless format
check. Apply formatting with `./mvnw spotless:apply`.

The load-style test logs its elapsed time and jobs-per-second, but asserts correctness (all jobs
completed exactly once) rather than a wall-clock target so it remains stable on shared CI hosts. The
same test and the 100-submission burst test provide the Stage 2 load evidence.

GitHub Actions runs `./mvnw verify` on every push to `main` and every pull request, then validates
the Compose configuration and builds the container image. The workflow is
[`.github/workflows/ci.yml`](.github/workflows/ci.yml); test reports and the JaCoCo report are
uploaded as artifacts.

## Load testing with k6

The k6 scenario in [`load/k6/job-load.js`](load/k6/job-load.js) exercises the same HTTP path clients
use: every iteration submits a job and polls it until it reaches a terminal state, so completion
latency includes outbox publication, broker delivery, and worker execution.

Start the Compose stack, then run:

```bash
docker compose up --build -d
k6 run load/k6/job-load.js
```

Tune the run with environment variables:

| Variable | Default | Purpose |
| --- | --- | --- |
| `VUS` | `20` | Concurrent virtual users |
| `DURATION` | `30s` | Test duration |
| `BASE_URL` | `http://localhost:8080` | API endpoint |
| `TENANT` | `k6-load` | Tenant header |
| `POLL_INTERVAL_MS` | `250` | Delay between status polls |
| `MAX_POLLS` | `120` | Poll budget before a job is counted as failed |
| `THINK_TIME_SECONDS` | `0.1` | Pause between iterations |

The run fails if more than 1% of checks or HTTP requests fail, submission p95 exceeds 1 s, or job
completion p95 exceeds 15 s. Example runs on a local Apple Silicon host against the Compose stack:

| VUs | Jobs completed | Throughput | Submission p95 | Completion p95 |
| --- | --- | --- | --- | --- |
| 20 | 1,109 in 30 s | 36.5 jobs/s | 24 ms | 528 ms |
| 50 | 2,652 in 30 s | 86.8 jobs/s | 25 ms | 531 ms |

These numbers illustrate behavior, not a capacity guarantee; rerun on the deployment host before
using them for sizing. Remove the stack afterward with `docker compose down -v`.

## Design documentation

- [`DESIGN_DECISIONS.md`](DESIGN_DECISIONS.md) — architectural decisions and rejected alternatives.
- [`docs/design.md`](docs/design.md) — lifecycle, schema, outbox, messaging, claiming, leases, API,
  and failure behavior.
