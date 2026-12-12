# RetryBox

RetryBox is a reliable background job processing engine built on Java 21, Spring Boot 4, and
PostgreSQL. Jobs are persisted in PostgreSQL, claimed with `FOR UPDATE SKIP LOCKED`, executed by
lease-fenced workers, and retried with exponential backoff. The service exposes a tenant-scoped HTTP
API for submission, inspection, cancellation, and manual recovery of dead jobs.

The delivery contract is **at-least-once execution with idempotent handlers**. An attempt may be
executed again after a worker crash, lease expiry, or ambiguous completion, so side effects must be
keyed by job id.

## Quick start

Requirements: Java 21, Docker, and the Maven wrapper.

```bash
docker compose up -d
./mvnw spring-boot:run
```

The API is available at `http://localhost:8080`, Swagger UI at
`http://localhost:8080/swagger-ui.html`, and health probes under `/actuator/health`.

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

## Configuration

Every runtime setting has an environment variable override. The most important ones:

| Variable | Default | Purpose |
| --- | --- | --- |
| `RETRYBOX_DB_URL` | `jdbc:postgresql://localhost:5432/retrybox` | JDBC URL |
| `RETRYBOX_DB_USER` / `RETRYBOX_DB_PASSWORD` | `retrybox` | Database credentials |
| `RETRYBOX_WORKER_ENABLED` | `true` | Run the claiming/execution runtime |
| `RETRYBOX_WORKER_CONCURRENCY` | `4` | Concurrent handler executions |
| `RETRYBOX_WORKER_QUEUE_CAPACITY` | `4` | Additional claimed jobs waiting for a worker |
| `RETRYBOX_HTTP_PORT` | `8080` | HTTP port |

Timing relationships are enforced at startup: the heartbeat interval must be shorter than the lease
duration, the poll interval must be shorter than the lease, and retry delays must be ordered.
See `src/main/resources/application.yml` for the complete set.

Run with the `prod` profile to disable Swagger UI and switch console logging to ECS JSON:

```bash
SPRING_PROFILES_ACTIVE=prod ./mvnw spring-boot:run
```

## Quality gates

```bash
./mvnw verify
```

`verify` runs unit tests, PostgreSQL-backed integration tests through Testcontainers
(`postgres:19-alpine3.25`), ArchUnit boundary rules, JaCoCo reporting, and a Spotless format check.
Apply formatting with `./mvnw spotless:apply`.

## Design documentation

- [`DESIGN_DECISIONS.md`](DESIGN_DECISIONS.md) — architectural decisions and rejected alternatives.
- [`docs/design.md`](docs/design.md) — lifecycle, schema, claiming, leases, API, and failure behavior.
