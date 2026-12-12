# RetryBox design

## 1. Scope

RetryBox accepts background jobs over HTTP, stores them in PostgreSQL, executes them with a bounded
worker pool, and exposes their lifecycle for inspection and control. Stage 1 is a single
modular-monolith deployment with one PostgreSQL database. The same artifact can run API-only by
setting `retrybox.worker.enabled=false`.

The reliability contract is **at-least-once execution**. A handler may run more than once when a
worker crashes, a lease expires, or a completion is fenced. Handlers must make their side effects
idempotent, using the job id as the idempotency key.

## 2. Runtime topology

```
                       ┌─────────────────────────────┐
   HTTP clients ──────►│  api (Spring MVC)           │
                       │  JobController              │
                       └──────────────┬──────────────┘
                                      │ submit / read / cancel / retry
                       ┌──────────────▼──────────────┐
                       │  job (domain services)      │
                       │  JobService, state machine  │
                       └──────────────┬──────────────┘
                                      │ JobRepository
                       ┌──────────────▼──────────────┐
                       │  persistence (JDBC)         │
                       │  JdbcJobRepository          │
                       └──────────────┬──────────────┘
                                      │
                       ┌──────────────▼──────────────┐
                       │  PostgreSQL                 │
                       │  jobs / attempts / events   │
                       └──────────────▲──────────────┘
                                      │ claim / renew / complete
                       ┌──────────────┴──────────────┐
                       │  execution (worker runtime) │
                       │  dispatcher, pool, handlers │
                       └──────────────▲──────────────┘
                                      │
                ┌─────────────────────┴─────────────────────┐
                │  retry (promotion)   recovery (sweeper)   │
                └───────────────────────────────────────────┘
```

Both API and worker paths use the same `JobRepository`. The worker role is optional at runtime; the
API remains usable without it.

## 3. Module responsibilities

| Package | Responsibility |
| --- | --- |
| `api` | HTTP contract, DTOs, tenant header, RFC 9457 problem details |
| `job` | Domain model, state machine, submission, admission, cancellation, retry semantics |
| `execution` | Handler contract, registry, dispatcher, worker pool, execution and outcome recording |
| `retry` | Failure classification, backoff policy, promotion of due retries |
| `recovery` | Lease heartbeat, cancellation delivery, expired-lease sweeping |
| `persistence` | All SQL and row mapping |
| `observability` | Database availability and job inventory gauges |
| `platform` | JSON canonicalization, hashing, payload validation helpers |
| `config` | Typed properties, scheduler, clock, worker identity, OpenAPI |

ArchUnit enforces that `job` does not depend on adapters, that `api` does not reach into persistence
or execution internals, and that module slices are cycle-free.

## 4. Domain model

### 4.1 Job states

```
                 claim                 success
   PENDING ──────────────► RUNNING ──────────────► COMPLETED
      │                      │
      │                      ├── transient failure ──► RETRY_WAIT ──► PENDING
      │                      │                              │
      │                      ├── permanent / exhausted ──► DEAD
      │                      │
      │                      └── cancellation observed ──► CANCELLED
      │
      └── cancel ────────────────────────────────────────► CANCELLED
```

- `PENDING`: eligible once `next_execution_at <= now`.
- `RUNNING`: owned by a worker through a lease.
- `RETRY_WAIT`: waiting for the backoff delay to elapse.
- `COMPLETED`, `DEAD`, `CANCELLED`: terminal. `DEAD` can be manually retried, which extends the
  attempt budget and returns the job to `PENDING`.

A failed execution is not a state. It is recorded as an attempt outcome (`SUCCEEDED`, `FAILED`,
`ABANDONED`, `STALE`, `CANCELLED`) in `job_attempts`.

### 4.2 Attempts and events

- `job_attempts` has one row per claim. It records worker, claim generation, start/finish times,
  outcome, error type/message, and duration.
- `job_events` is an append-only lifecycle trail: `SUBMITTED`, `CLAIMED`, `CLAIM_RELEASED`,
  `COMPLETED`, `RETRY_SCHEDULED`, `RETRY_PROMOTED`, `DEAD`, `CANCELLED`, `CANCEL_REQUESTED`,
  `MANUAL_RETRY`, `LEASE_EXPIRED`, `STALE_RESULT_REJECTED`.

Events share the transaction of the state change they describe.

## 5. Schema

`V1__create_job_tables.sql` creates:

- `jobs`: identity, tenant, type, canonical JSONB payload, payload schema version and hash, state,
  priority, attempt counters, schedule, timestamps, lease fields, claim generation, idempotency key,
  last error, and optimistic `version`.
- `job_attempts`: execution history with a unique `(job_id, attempt_number)` constraint.
- `job_events`: lifecycle audit trail.

Important indexes:

```sql
CREATE INDEX ix_jobs_claim ON jobs (status, priority, next_execution_at, created_at);
CREATE INDEX ix_jobs_lease ON jobs (status, lease_expires_at);
CREATE UNIQUE INDEX ux_jobs_tenant_idempotency
    ON jobs (tenant_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
```

The claim index matches the scheduler order: lowest priority value first, then earliest due time,
then FIFO by creation.

## 6. Atomic claiming

A worker claims at most one job per call:

```sql
WITH candidate AS (
    SELECT id
    FROM jobs
    WHERE status = 'PENDING'
      AND next_execution_at <= :now
      AND attempt_count < max_attempts
    ORDER BY priority ASC, next_execution_at ASC, created_at ASC
    LIMIT 1
    FOR UPDATE SKIP LOCKED
)
UPDATE jobs j
SET status = 'RUNNING',
    locked_by = :workerId,
    lease_expires_at = :leaseUntil,
    started_at = COALESCE(j.started_at, :now),
    attempt_count = attempt_count + 1,
    claim_generation = claim_generation + 1,
    version = version + 1
FROM candidate c
WHERE j.id = c.id
RETURNING j.*;
```

The candidate selection and the state change happen in one statement. `SKIP LOCKED` means
concurrent workers step over each other's in-flight rows instead of blocking. `attempt_count` is
incremented at claim time so a worker crash still consumes an attempt. A `job_attempts` row and a
`CLAIMED` event are inserted in the same transaction.

The dispatcher acquires a permit before claiming, so the number of claimed-but-not-running jobs is
bounded by worker concurrency plus queue capacity.

## 7. Leases, heartbeat, and fencing

- The lease is `lease_expires_at = now + lease-duration` at claim time.
- A heartbeat runs every `heartbeat-interval` and extends the lease while the handler executes.
- Every completion, release, and renewal includes `claim_generation` and `locked_by` predicates.
- If renewal is fenced, the heartbeat marks the executor as no longer owning the job and interrupts
  the handler. A late completion is rejected by the predicate (`updated == 0`), the attempt is marked
  `STALE`, and a `STALE_RESULT_REJECTED` event is written.
- If the execution deadline (`max-execution-time`) is exceeded, the heartbeat stops renewing and
  interrupts the handler. The outcome path still runs; if the lease is lost first, recovery owns the
  job.
- A transient database failure during renewal does not immediately declare ownership lost. Completion
  remains fenced, and the recovery sweeper reconciles the lease if the outage outlasts it.

## 8. Retry policy

`FailureClassifier` maps:

| Failure | Classification |
| --- | --- |
| `PermanentJobException` | permanent |
| `IllegalArgumentException` (payload validation) | permanent |
| `JobHandlerNotFoundException` | permanent |
| `RetryableJobException` | transient |
| anything else | transient (conservative default) |

For a transient failure with attempts remaining:

```
delay = min(initialDelay * multiplier^(attempt - 1), maxDelay)
delay = delay * random(1 - jitter, 1 + jitter)
```

The job becomes `RETRY_WAIT` with `next_execution_at = now + delay`. A scheduler promotes due jobs to
`PENDING`, writing `RETRY_PROMOTED`. A permanent failure or exhausted budget moves the job directly
to `DEAD`.

## 9. Recovery

`RecoveryScheduler` periodically selects expired `RUNNING` jobs with `FOR UPDATE SKIP LOCKED` and, per
job, in a transaction:

- cancellation requested → `CANCELLED`
- attempts exhausted → `DEAD`
- otherwise → `PENDING` with `next_execution_at = now`

Recovery increments `claim_generation`, clears ownership/lease fields, sets `completed_at` for
terminal outcomes, closes the abandoned attempt, and appends `LEASE_EXPIRED`. The generation increment
fences the previous worker even if it is still alive.

## 10. Cancellation

| Current state | Behavior |
| --- | --- |
| `PENDING` / `RETRY_WAIT` | Conditional update to `CANCELLED`, `completed_at = now` |
| `RUNNING` | Set `cancel_requested_at` once; heartbeat interrupts handler; executor records outcome |
| `COMPLETED` / `DEAD` / `CANCELLED` | `409 Conflict` |

If a `RUNNING` job's lease expires with a cancellation request, recovery resolves it to `CANCELLED`
rather than scheduling another attempt. Repeated cancellation requests for a running job are
idempotent and return the existing request timestamp.

## 11. Idempotent submission

`POST /api/jobs` accepts an optional `Idempotency-Key`. Uniqueness is per tenant.

1. Compute a SHA-256 hash over: tenant, type, canonical payload, schema version, priority, max
   attempts, and requested schedule.
2. If the key exists with the same hash, return the original job with `200` and
   `Idempotency-Replayed: true`.
3. If the key exists with a different hash, return `409` (`urn:retrybox:problem:idempotency-conflict`).
4. On a concurrent unique-key violation, re-read the winner and replay or conflict.

Canonical JSON sorts object keys recursively and preserves array order. PostgreSQL `JSONB` may
reformat the stored text representation; semantic JSON comparison is required by consumers.

## 12. API

All endpoints require `X-Tenant-Id`. The header is validated and every query is tenant-scoped.

| Method | Path | Result |
| --- | --- | --- |
| `POST` | `/api/jobs` | `202` accepted, or `200` idempotent replay |
| `GET` | `/api/jobs/{id}` | Job details |
| `GET` | `/api/jobs?status=&type=&page=&size=` | Tenant job page |
| `POST` | `/api/jobs/{id}/cancel` | `202` cancellation applied or requested |
| `POST` | `/api/jobs/{id}/retry` | `202` dead job returned to `PENDING` |
| `GET` | `/api/jobs/{id}/attempts` | Attempt history |
| `GET` | `/api/jobs/{id}/events` | Lifecycle events |

Submission body:

```json
{
  "type": "EMAIL_NOTIFICATION",
  "payload": {"recipient": "user@example.com", "subject": "Welcome"},
  "payloadSchemaVersion": 1,
  "priority": 100,
  "maxAttempts": 5,
  "scheduledAt": "2026-01-01T00:00:00Z"
}
```

Only `type` and `payload` are required. Defaults: schema version 1, priority 100 (lower runs first),
max attempts from configuration. `scheduledAt` in the past is treated as immediate.

Errors use RFC 9457 `application/problem+json` with a stable `urn:retrybox:problem:*` type:

| Status | Type | Cause |
| --- | --- | --- |
| `400` | `validation-failed` / `invalid-request` | Invalid body, enum, JSON, tenant, or page |
| `404` | `job-not-found` | Missing job or job in another tenant |
| `409` | `idempotency-conflict` | Same key, different request hash |
| `409` | `invalid-job-state` | Cancel/retry not allowed from current state |
| `409` | `concurrent-submission-conflict` | Lost a concurrent unique-key race |
| `429` | `admission-limit-exceeded` | Tenant pending limit reached |
| `503` | `database-unavailable` | Datastore temporarily unavailable |

The API exception handler is ordered ahead of Boot's default problem-details handler so these
contracts win.

## 13. Admission and validation

- Tenant id: `[A-Za-z0-9_-]{1,64}`.
- Idempotency key: at most 128 characters; blank is treated as absent.
- Canonical payload: at most `max-payload-bytes` (default 64 KiB).
- Priority: 0–1000.
- Max attempts: 1–`max-allowed-attempts`.
- Page size: 1–`max-page-size`.
- Schema version: exactly 1 in this deployment.
- Pending jobs per tenant: `max-pending-per-tenant` (default 10,000).

## 14. Worker lifecycle

1. Application context starts, Flyway migrates the schema.
2. `WorkerRuntime` starts recovery and retry promotion, then schedules the poll loop.
3. Each poll claims while permits and due jobs are available, submitting executions to a bounded pool.
4. On shutdown: stop claiming, stop maintenance tasks, interrupt idle workers, drain for
   `shutdown-grace`, then release or abandon unfinished work.
5. `@PreDestroy` on the worker state interrupts remaining daemon threads. Leases recover anything
   that could not finish.

Worker threads are daemon threads so a handler that ignores interrupts cannot block JVM exit.

## 15. Observability

Micrometer counters/gauges cover submissions, completions by type/status/outcome, retries, dead
jobs, lease loss, stale results, deadline overruns, admission rejections, idempotent replays,
conflicts, and current job inventory by status. `DatabaseAvailability` and `JobInventoryMetrics`
provide operational gauges.

Actuator exposes health, info, metrics, and Prometheus. The console log pattern includes job, worker,
and attempt MDC-style fields; the `prod` profile emits ECS JSON.

## 16. Failure behavior summary

| Failure | Outcome |
| --- | --- |
| Handler throws transient exception | `RETRY_WAIT` with backoff until budget exhausted, then `DEAD` |
| Handler throws permanent/invalid payload | `DEAD` immediately |
| No handler registered | `DEAD` immediately |
| Worker crashes mid-handler | Lease expires; recovery resets to `PENDING` or `DEAD` |
| Worker pauses past lease | Next heartbeat is fenced; late completion rejected as stale |
| Worker cannot reach database during renewal | Completion stays fenced; recovery reconciles after outage |
| Handler ignores cancellation interrupt | Runs until deadline; recovery resolves to `CANCELLED` if requested |
| Completion arrives after recovery | Fenced by claim generation; attempt marked `STALE` |
| Same idempotency key, same request | Original job returned, no duplicate |
| Same idempotency key, different request | `409` conflict |
| Database unavailable on API request | `503` with `Retry-After` |

## 17. Testing strategy

- Unit tests: state machine, retry policy, failure classification, canonical JSON/hash, executor
  outcome resolution and fencing behavior.
- Repository integration tests against `postgres:19-alpine3.25`: priority claiming, concurrent
  `SKIP LOCKED` claims, lease fencing, recovery outcomes, retry promotion, manual retry, idempotency
  uniqueness, and tenant-scoped listing.
- Service integration tests: submission, replay/conflict races, admission, cancellation, manual
  retry.
- API integration tests: contract statuses, headers, problem details, tenant isolation.
- Execution integration tests: real worker runtime completes jobs, invalid payloads go `DEAD`, and
  concurrent jobs produce one attempt each.
- ArchUnit: dependency directions and cycle freedom.

The suite is self-contained: Testcontainers starts the same PostgreSQL image used by
`compose.yaml`, and the worker is disabled for API/repository tests.

## 18. Stage 2 evolution

Stage 2 adds RabbitMQ, a transactional outbox, and multiple worker deployments. The database remains
the source of truth; messaging is a wake-up/fan-out mechanism. API and worker roles can already be
separated with `retrybox.worker.enabled=false`. No schema migration milestone is required because the
outbox is additive.
