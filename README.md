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

```bash
docker compose up -d
./mvnw spring-boot:run
```

Docker Compose starts PostgreSQL 19 and RabbitMQ 4.4. The API is available at
`http://localhost:8080`, Swagger UI at `http://localhost:8080/swagger-ui.html`, health probes under
`/actuator/health`, and the RabbitMQ management UI at `http://localhost:15672` (credentials
`retrybox` / `retrybox`).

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
| `RETRYBOX_WORKER_QUEUE_CAPACITY` | `4` | Additional claimed jobs waiting for a worker |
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
ArchUnit boundary rules, JaCoCo reporting, and a Spotless format check. Apply formatting with
`./mvnw spotless:apply`.

## Design documentation

- [`DESIGN_DECISIONS.md`](DESIGN_DECISIONS.md) — architectural decisions and rejected alternatives.
- [`docs/design.md`](docs/design.md) — lifecycle, schema, outbox, messaging, claiming, leases, API,
  and failure behavior.
