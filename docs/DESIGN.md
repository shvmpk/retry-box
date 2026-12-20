# RetryBox design

This document explains how RetryBox works, why it is built this way, and how to run it. For the
shorter overview, see [`README.md`](../README.md). For the trade-offs behind these choices, see
[`DESIGN_DECISIONS.md`](DESIGN_DECISIONS.md).

## 1. Scope

RetryBox accepts background jobs over HTTP, stores them in PostgreSQL, runs them with a bounded
worker pool, and exposes their lifecycle for inspection and control. It is a modular monolith. An
optional RabbitMQ transport plus a transactional outbox lets API and worker instances run
separately.

PostgreSQL is always the system of record. RabbitMQ only carries short-lived "job ready"
notifications. Messaging can be turned off, in which case workers poll PostgreSQL directly.

The reliability promise is **at-least-once execution with idempotent handlers**. A handler may run
more than once when a worker crashes, a lease expires, a result arrives after ownership was lost, or
a notification is delivered again. Handlers must make their side effects safe to repeat, using the
job id as the idempotency key.

## 2. Runtime topology

```text
   HTTP clients
        │
        ▼
┌──────────────────────┐          ┌──────────────────────────────────────┐
│ API role             │          │ Worker role (1..N)                   │
│ JobController        │          │ JobMessageConsumer (messaging mode)  │
│ DashboardController  │          │ JobDispatcher / WorkerPool (polling) │
│ JobService           │          │ JobExecutor                          │
│ OutboxPublisher      │          │ Recovery / Retry / Retention         │
└──────────┬───────────┘          │ OutboxPublisher                      │
           │                      └──────────┬───────────────────────────┘
           │ SQL                             │ SQL        ▲ consume
           ▼                                 ▼            │
┌──────────────────────────────────────────────────┐      │
│ PostgreSQL                                       │      │
│ jobs / job_attempts / job_events / outbox_events │      │
└──────────────────────────────────────────────────┘      │
           │ outbox rows                                 │
           ▼                                             │
┌──────────────────────────────────────────────────┐      │
│ RabbitMQ                                         │      │
│ retrybox.jobs ──► retrybox.jobs.ready ───────────┼──────┘
│ retrybox.jobs.dlx ──► retrybox.jobs.dead         │
└──────────────────────────────────────────────────┘
```

Every role uses the same artifact and the same repositories. An API-only instance sets
`retrybox.worker.enabled=false`; it can still serve HTTP and, when messaging is enabled, run the
outbox publisher because it accepts new jobs. A worker instance enables the worker runtime, consumes
notifications when messaging is enabled, runs recovery, retry promotion, and retention cleanup, and
also runs the outbox publisher so retry and recovery notifications get sent. A single all-in-one
instance runs both roles.

When messaging is disabled, no outbox publisher runs. Workers use the PostgreSQL polling loop
instead. In that mode the outbox rows written by the normal job transactions stay unpublished.

## 3. Module responsibilities

| Package | Responsibility |
| --- | --- |
| `api` | HTTP endpoints, request/response DTOs, tenant header, RFC 9457 problem details, SSE streams |
| `job` | Repository interfaces, filters and pagination for the job core |
| `job.domain` | Framework-free job records, status/type enums, state machine, domain exceptions |
| `job.application` | Submission, admission, cancellation, metrics, application services and commands |
| `outbox` | Outbox event model, repository contract, notification event factory |
| `messaging` | RabbitMQ topology, publication, consumption, delivery metrics, broker probes |
| `execution` | Handler contract, registry, execution policy hook, dispatcher, worker pool, outcome recording |
| `retry` | Failure classification, backoff policy, promotion of due retries |
| `recovery` | Lease heartbeat, cancellation delivery, expired-lease sweeping |
| `maintenance` | Bounded background retention cleanup for aged outbox rows and terminal job events |
| `persistence` | All SQL and row mapping, including outbox, dashboard, and retention queries |
| `observability` | Database availability, job inventory gauges, and independent system status probes |
| `platform` | JSON canonicalization, hashing, payload validation helpers, tenant allowlist access |
| `config` | Typed properties, deployment limits, scheduler, clock, worker identity, OpenAPI |
| `demo` | Opt-in demo seeder, disabled by default |

The built-in `execution.handler` classes (`EMAIL_NOTIFICATION`, `REPORT_GENERATION`,
`FILE_PROCESSING`) are reference handlers. They validate payloads and log that they reached the
integration boundary. They do not call a real email provider, report store, or object storage. A
real deployment adds or replaces handlers that perform those side effects safely by job id.

ArchUnit enforces the package boundaries:

- The `job` core does not depend on adapters (`api`, `persistence`, `execution`, `recovery`,
  `retry`).
- `job.domain` does not depend on `job.application` or the root `job` package.
- `api` does not depend on `persistence`, `execution`, `recovery`, or `retry` internals.
- `persistence` does not depend on `api`, `execution`, `recovery`, or `retry`.
- `execution` does not depend on `api` or `persistence`.
- Module slices are free of cycles.
- `@RestController` classes live in `api`.
- `JobHandler` implementations are annotated `@Component`.

The operator console in `web/` is a separate React single-page app. It uses only the HTTP API and is
served as static files by nginx, so it adds no server-side state and no CORS requirement.

## 4. Domain model

### 4.1 Job states

```text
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
   RETRY_WAIT ── cancel ─────────────────────────────────► CANCELLED
```

- `PENDING`: waiting to be claimed. It becomes eligible when `next_execution_at <= now`.
- `RUNNING`: owned by one worker through a lease.
- `RETRY_WAIT`: waiting for a retry backoff delay to pass.
- `COMPLETED`, `DEAD`, `CANCELLED`: terminal. `DEAD` can be retried manually; that extends the
  attempt budget and returns the job to `PENDING` without deleting history.

A failed execution is not a job state. It is recorded as an attempt outcome (`SUCCEEDED`, `FAILED`,
`ABANDONED`, `STALE`, or `CANCELLED`) in `job_attempts`.

### 4.2 Attempts and events

- `job_attempts` has one row per claim. It records the worker, claim generation, start and finish
  times, outcome, error type and message, and duration.
- `job_events` is an append-only lifecycle trail: `SUBMITTED`, `CLAIMED`, `CLAIM_RELEASED`,
  `COMPLETED`, `RETRY_SCHEDULED`, `RETRY_PROMOTED`, `DEAD`, `CANCELLED`, `CANCEL_REQUESTED`,
  `MANUAL_RETRY`, `LEASE_EXPIRED`, and `STALE_RESULT_REJECTED`.

Events share the transaction of the state change they describe. Outbox rows do too, when the change
makes a job runnable.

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

The claim index matches the polling order: lowest priority value first, then earliest due time, then
oldest creation time.

`V2__create_outbox_events.sql` adds the outbox:

```sql
CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    payload JSONB NOT NULL,
    available_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    last_error TEXT
);

CREATE INDEX ix_outbox_dispatch
    ON outbox_events (next_attempt_at, available_at, created_at)
    WHERE published_at IS NULL;

CREATE INDEX ix_outbox_aggregate
    ON outbox_events (aggregate_type, aggregate_id, created_at);
```

`ix_outbox_dispatch` only covers unpublished rows, so published history does not slow down the
publisher. `ix_outbox_aggregate` supports inspecting the notification trail for a job.

`V3__add_dashboard_indexes.sql` adds indexes for tenant/status queries, event time, and finished
attempts (`ix_jobs_tenant_status_next`, `ix_job_events_occurred_at`,
`ix_job_attempts_finished_at`). `V4__notify_job_changes.sql` adds an `AFTER INSERT` trigger on
`job_events` that calls `pg_notify('retrybox_job_events', ...)` with the event id, tenant id, job id,
event type, previous and new state, and timestamp. This notification is only for live dashboard
streams, not job dispatch. Workers still claim jobs through the database queue or RabbitMQ.

`V5__add_retention_indexes.sql` adds a partial index on `outbox_events (published_at)` for published
rows, so retention can find aged rows without scanning unpublished delivery intents. The existing
`job_events (occurred_at)` index from `V3` serves the terminal-event sweep.

## 6. Claiming

A worker claims at most one job per short database transaction. In database-polling mode, the
claim is one statement:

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
    updated_at = :now,
    attempt_count = attempt_count + 1,
    claim_generation = claim_generation + 1,
    version = version + 1
FROM candidate c
WHERE j.id = c.id
RETURNING j.*;
```

Candidate selection and the state change happen in one statement. `SKIP LOCKED` means concurrent
workers skip each other's in-progress rows instead of waiting. `attempt_count` goes up at claim time,
so a crash still uses one attempt. A `job_attempts` row and a `CLAIMED` event are inserted in the
same transaction.

With messaging enabled, workers do not run the polling loop. A notification claims one job by id:

```sql
UPDATE jobs
SET status = 'RUNNING',
    locked_by = :workerId,
    lease_expires_at = :leaseUntil,
    started_at = COALESCE(started_at, :now),
    updated_at = :now,
    attempt_count = attempt_count + 1,
    claim_generation = claim_generation + 1,
    version = version + 1
WHERE id = :jobId
  AND status = 'PENDING'
  AND next_execution_at <= :now
  AND attempt_count < max_attempts
RETURNING *;
```

The same fencing, attempt history, and lease rules apply. This `WHERE` clause is why duplicate
notifications are harmless: only one consumer can move the job out of `PENDING`.

### 6.1 Priority and ordering

`priority` is stored on every job and is always visible in the API and schema. In database-polling
mode, claims order by `priority ASC, next_execution_at ASC, created_at ASC`. Lower numbers are
claimed first, so priority controls claim order in that mode.

In messaging mode, workers do not scan the jobs table. A notification names one job id and travels
through the single FIFO ready queue `retrybox.jobs.ready`. Broker delivery follows publication order,
not priority. Priority is still stored and is still used for claim order by polling deployments, but
it does **not** reorder RabbitMQ notifications. In both modes, concurrent worker lanes mean execution
and completion order are not guaranteed.

This is a deliberate limitation of the messaging mode. Strict priority in messaging mode would need
either one queue and consumer group per priority band, or a scheduler that holds lower-priority
notifications until higher-priority work is empty. Both create starvation and fairness problems: a
steady stream of high-priority work can block lower priorities forever. A production extension should
use a few priority bands with reserved consumer capacity and an aging rule, not unlimited strict
priority. Until then, deployments that want claims to follow priority order should disable messaging
and use database polling, accepting that concurrent workers can still finish out of order.

## 7. Leases, heartbeat, and fencing

- At claim time, the lease ends at `now + lease-duration`.
- A heartbeat runs every `heartbeat-interval` and extends the lease while the handler runs.
- Completion, release, and renewal all require the job id, `RUNNING` status, `claim_generation`, and
  `locked_by` worker id to match.
- If renewal is fenced, the heartbeat marks the executor as no longer owning the job and interrupts
  the handler. A late completion is rejected by the predicate (`updated == 0`), the attempt is marked
  `STALE`, and a `STALE_RESULT_REJECTED` event is written.
- If the execution deadline (`max-execution-time`) is exceeded, the heartbeat stops renewing and
  interrupts the handler. The outcome path still runs; if the lease is already lost, recovery owns
  the job.
- A short database failure during renewal does not immediately declare ownership lost. Completion is
  still fenced, and the recovery sweep reconciles the lease if the outage outlasts it.

## 8. Retry policy

`FailureClassifier` classifies failures as follows:

| Failure | Classification |
| --- | --- |
| `PermanentJobException` | permanent |
| `IllegalArgumentException` (payload validation) | permanent |
| `JobHandlerNotFoundException` | permanent |
| `RetryableJobException` | transient |
| anything else | transient (the conservative default) |

For a transient failure with attempts remaining:

```text
delay = min(initialDelay * multiplier^(attempt - 1), maxDelay)
delay = delay * random(1 - jitter, 1 + jitter)
```

The job moves to `RETRY_WAIT` with `next_execution_at = now + delay`. `RetryScheduler` promotes due
jobs to `PENDING` in a transaction that also inserts a `RETRY_PROMOTED` event and outbox row. A
permanent failure or an exhausted attempt budget moves the job straight to `DEAD`.

Retry policy is configurable per job type. `retrybox.retry` is the global baseline, and
`retrybox.retry.policies.<job-type>` can override any subset of `initial-delay`, `max-delay`,
`multiplier`, `jitter`, and `default-max-attempts`. Fields that are not set inherit the global value.
The type-specific `default-max-attempts` also applies when a submission omits `maxAttempts`; an
explicit request wins. The defaults give email notifications 8 attempts, reports 3 attempts, and
file processing 5 attempts.

Startup rejects a type policy whose initial delay exceeds its maximum, whose multiplier is below
`1.0`, whose jitter is outside `[0, 1]`, whose attempt budget is outside `1` to
`retrybox.retry.max-allowed-attempts`, or whose key does not match a supported job type.

The PostgreSQL-backed scheduler is the only retry scheduler for job execution. RabbitMQ delayed retry
is only for notifications the consumer could not process. Manual retry is separate: a `DEAD` job can
be returned to `PENDING` with an extra budget (`retrybox.retry.manual-retry-budget`, default 3
attempts).

## 9. Recovery

`RecoveryScheduler` periodically selects expired `RUNNING` jobs with `FOR UPDATE SKIP LOCKED` and
handles each job in a transaction:

- Cancellation was requested → `CANCELLED`.
- Attempt budget is exhausted → `DEAD`.
- Otherwise → `PENDING` with `next_execution_at = now`, plus a `LEASE_RECOVERED` outbox row.

Recovery increments `claim_generation`, clears ownership and lease fields, sets `completed_at` for a
terminal result, closes the abandoned attempt as `ABANDONED`, and appends a `LEASE_EXPIRED` event. It
also sets `last_error` to note the expired lease. The generation increment fences the previous worker
even if that worker is still alive. Recovery runs only on worker instances.

## 10. Transactional outbox

### 10.1 Atomicity

A job becoming runnable and its notification intent must commit together. These transitions insert
an `outbox_events` row in the same database transaction as the job change:

| Transition | Reason |
| --- | --- |
| Submission | `SUBMITTED` |
| Claim release | `CLAIM_RELEASED` |
| Lease recovery to `PENDING` | `LEASE_RECOVERED` |
| Retry promotion | `RETRY_PROMOTED` |
| Manual retry | `MANUAL_RETRY` |

If a consumer sees a notification before the job is due, it writes a `DEFERRED_NOTIFICATION` outbox
row with `available_at` set to the job's execution time.

If the job transaction rolls back, the outbox row rolls back too. If it commits, the notification
intent survives broker outages and process crashes. When messaging is disabled, no publisher runs, so
these rows stay unpublished.

### 10.2 Publication

When messaging is enabled, `OutboxPublisherRuntime` runs `OutboxPublisher` on every role. Each cycle:

1. Claims a batch of due rows (`published_at IS NULL`, `available_at <= now`,
   `next_attempt_at <= now`) ordered by `available_at` and `created_at`, using `FOR UPDATE SKIP LOCKED`.
2. Moves `next_attempt_at` forward by the publisher lease and increments `attempts`. This stops two
   publishers from working the same row at once and releases rows if a publisher crashes.
3. Publishes a persistent JSON message with `messageId` equal to the outbox event id.
4. Waits for broker settlement for up to `publish-confirm-timeout`.
5. Marks `published_at` only after the broker accepts the message.
6. On failure, records the error (truncated to 2,048 characters), schedules exponential backoff
   (`publish-initial-backoff`, doubling up to `publish-max-backoff`), and defers the rest of the
   claimed batch to the same retry time. It stops the batch so a broker outage does not burn every
   row's retry budget.

A crash after the broker accepts a message but before `markPublished` republishes the row after the
lease. This is intentional: publication is at-least-once, and the consumer's targeted claim prevents
duplicate execution.

### 10.3 Message shape

```json
{
  "eventId": "b5c7...",
  "jobId": "0f31...",
  "eventType": "JOB_READY",
  "occurredAt": "2026-12-12T11:30:00Z"
}
```

The consumer needs only `jobId`. The other fields help with debugging and broker inspection. The
database outbox payload stores `jobId`, `jobType`, `tenantId`, and `reason` for audit.

## 11. RabbitMQ topology and delivery semantics

### 11.1 Topology

| Resource | Kind | Purpose |
| --- | --- | --- |
| `retrybox.jobs` | durable direct exchange | Accepts `job.ready` publications |
| `retrybox.jobs.ready` | durable quorum queue | Work notifications, routing key `job.ready` |
| `retrybox.jobs.dlx` | durable direct exchange | Dead-letter routing |
| `retrybox.jobs.dead` | durable quorum queue | Poison and exhausted notifications, routing key `job.dead` |

The ready queue has a delivery limit of `consumer-max-retries + 1` (default 121), a dead-letter
exchange, and a dead-letter routing key. Quorum queues give durable replicated storage and
broker-side delayed retry. The listener uses manual settlement, disables default requeue, creates
one consumer per worker concurrency slot, and sets one initial credit per consumer. Handlers run
synchronously on the consumer lane, so one credit means a busy lane receives no more notifications. A
long job cannot prefetch messages and block unrelated work behind it. Concurrency comes from the
consumer count (`retrybox.worker.concurrency`), not from prefetching.

The dead-letter queue is separate from application-level `DEAD` jobs. A dead-lettered notification is
an operations signal. The job itself stays in PostgreSQL and is handled by its lease or retry path,
or by republishing its notification if needed.

### 11.2 Consumption and acknowledgment

A consumer handles a notification as follows:

1. If the worker runtime is not accepting work, requeue without touching the database.
2. Parse `jobId`. A malformed body is discarded to the dead-letter queue and counted as poison.
3. Call `claimById`. If the claim succeeds, run the handler synchronously through the executor.
4. If the executor reports the outcome was persisted (including a stale result that was fenced out),
   accept the message.
5. If the job cannot be claimed:
   - unknown job → discard to the dead-letter queue;
   - not due yet → write a deferred outbox event and accept;
   - otherwise → treat it as a duplicate, accept, and increment the duplicate counter.
6. If the executor cannot persist an outcome, or claiming or execution throws a transient
   infrastructure error, use broker delayed retry with `consumer-retry-delay`. If delayed retry
   itself fails, requeue the message.
7. When the delivery count reaches `consumer-max-retries`, discard to the dead-letter queue instead
   of retrying again.

`accept()` is sent only after the database records the outcome (or ownership is already lost). A
crash before settlement causes redelivery, which is safe because `claimById` is atomic. A business
failure is saved as a failed attempt and the next state (`RETRY_WAIT` or `DEAD`) before
acknowledgment; it never goes to the broker dead-letter queue.

### 11.3 Retry domains

There are three separate retry mechanisms:

| Mechanism | Owns | Trigger |
| --- | --- | --- |
| Broker delayed retry | Notification delivery | Database/broker infrastructure failure in the consumer |
| PostgreSQL retry scheduler | Job execution | Handler failure classified as transient |
| Lease recovery | Abandoned executions | Worker crash, expired lease, lost heartbeat |

Keeping them separate means the attempt budget, backoff policy, and `job_events` trail stay
authoritative in PostgreSQL. The broker absorbs short transport failures without hot loops.

## 12. Cancellation

| Current state | Behavior |
| --- | --- |
| `PENDING` / `RETRY_WAIT` | Conditional update to `CANCELLED`, `completed_at = now` |
| `RUNNING` | Set `cancel_requested_at` once; heartbeat interrupts handler; executor records outcome |
| `COMPLETED` / `DEAD` / `CANCELLED` | `409 Conflict` |

If a `RUNNING` job loses its lease while a cancellation request is set, recovery resolves it to
`CANCELLED` instead of scheduling another attempt. Repeated cancellation requests for a running job
are idempotent and return the existing job with its request timestamp.

## 13. Idempotent submission

`POST /api/jobs` accepts an optional `Idempotency-Key`. Uniqueness is per tenant.

1. Compute a SHA-256 hash over tenant, job type, canonical payload, schema version, priority, max
   attempts, and the requested schedule.
2. If the key exists with the same hash, return the original job with `200` and
   `Idempotency-Replayed: true`.
3. If the key exists with a different hash, return `409` (`urn:retrybox:problem:idempotency-conflict`).
4. On a concurrent unique-key violation, re-read the winning job and replay it or return a conflict.
   If the row cannot be read, return `409` (`urn:retrybox:problem:concurrent-submission-conflict`).

Canonical JSON sorts object keys recursively and keeps array order. PostgreSQL `JSONB` may reformat
the stored text, so consumers should compare JSON values, not bytes.

## 14. API

Tenant-scoped endpoints use `X-Tenant-Id`. The value must be in `retrybox.tenants.allowed`, and every
query on those endpoints is scoped by tenant. The job stream also accepts the tenant as a validated
`tenantId` query parameter because browser `EventSource` cannot set headers; the header wins when
both are present.
`GET /api/config` and `GET /api/system/status` are deployment-wide, read-only dashboard and operations
endpoints. They do not require a tenant header.

| Method | Path | Result |
| --- | --- | --- |
| `POST` | `/api/jobs` | `202` accepted, or `200` idempotent replay |
| `GET` | `/api/jobs/{id}` | Job details |
| `GET` | `/api/jobs?status=&type=&page=&size=` | Tenant job page |
| `POST` | `/api/jobs/{id}/cancel` | `202` cancellation applied or requested |
| `POST` | `/api/jobs/{id}/retry` | `202` dead job returned to `PENDING` |
| `GET` | `/api/jobs/{id}/attempts` | Attempt history |
| `GET` | `/api/jobs/{id}/events` | Lifecycle events |
| `GET` | `/api/jobs/{id}/stream` | `text/event-stream` live lifecycle updates for one job |
| `GET` | `/api/dashboard/summary` | Tenant status counts, backlog age, windowed metrics, limits |
| `GET` | `/api/dashboard/activity?hours=1..168` | Zero-filled hourly lifecycle buckets |
| `GET` | `/api/config` | Dashboard deployment configuration |
| `GET` | `/api/system/status` | Independent database, outbox, broker, and worker status |

`GET /api/config` returns effective submission `limits` (`maxAttempts`, `maxPayloadBytes`,
`maxPageSize`, `priorityMax`, `maxPendingPerTenant`, `supportedPayloadSchemaVersion`), the `tenants`
allowlist, `defaultTenant` (the first configured tenant), and the job-type catalog. Each catalog entry
has `type`, `label`, `description`, `defaultMaxAttempts`, `defaultPriority`, and a starter payload
`template`. The dashboard loads this before rendering so tenant choices, filters, validation limits,
and templates match server configuration.

`GET /api/system/status` returns `generatedAt`, `demoMode`, `database`, `outbox`, `broker`, and
`worker` snapshots as described in section 17. It still returns `200` with degraded fields when a
dependency is down.

The job stream checks that the job belongs to the tenant before opening the emitter, sends a `ready`
event, and then sends `job-change` events when rows are inserted into `job_events`. Each API instance
listens on the PostgreSQL channel lazily when its first stream subscriber connects, so changes from
workers in other processes are visible. The stream sends a keepalive comment every 20 seconds and
closes after 30 minutes; `EventSource` reconnects automatically. Notifications are best-effort
invalidation hints with no replay. The dashboard refetches the job, attempts, and events on every
`ready` event and after debounced `job-change` bursts, pauses its own polling only while the stream is
live, and falls back to polling while the stream is connecting, reconnecting, or unavailable.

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

Only `type` and `payload` are required. Defaults are schema version 1, priority 100 (lower runs first
in polling mode), and the per-type or global max attempts from configuration. A `scheduledAt` in the
past is treated as immediate.

Errors use RFC 9457 `application/problem+json` with a stable `urn:retrybox:problem:*` type:

| Status | Type | Cause |
| --- | --- | --- |
| `400` | `validation-failed` / `invalid-request` | Invalid body, enum, JSON, tenant (including a tenant outside the allowlist), or page |
| `404` | `job-not-found` | Missing job or job in another tenant |
| `409` | `idempotency-conflict` | Same key, different request hash |
| `409` | `invalid-job-state` | Cancel or retry not allowed from the current state |
| `409` | `concurrent-submission-conflict` | Lost a concurrent unique-key race |
| `429` | `admission-limit-exceeded` | Tenant pending limit reached (`Retry-After: 1`) |
| `503` | `database-unavailable` | Datastore temporarily unavailable (`Retry-After: 5`) |

The API exception handler runs ahead of Spring Boot's default problem-details handler so these
contracts win.

## 15. Admission and validation

- Tenant id: `[A-Za-z0-9_-]{1,64}`.
- Tenant allowlist: every tenant-scoped request must use a tenant in `retrybox.tenants.allowed`
  (default `demo`; the first entry is the dashboard default). Startup rejects an empty allowlist or an
  invalid tenant id. When demo mode is enabled, `retrybox.demo.tenant` (default `demo`) must be in the
  allowlist.
- Idempotency key: trimmed; blank is treated as absent; at most 128 characters.
- Canonical payload: at most `max-payload-bytes` (default 65,536 bytes, 64 KiB).
- Priority: 0–1000.
- Max attempts: 1 to `max-allowed-attempts` (default 20). When omitted, the job type's default
  applies.
- Page index: 0 or greater. Page size: 1 to `max-page-size` (default 100).
- Schema version: exactly 1 in this deployment.
- Pending jobs per tenant: a new submission is rejected when the tenant already has
  `max-pending-per-tenant` (default 10,000) jobs in `PENDING`.

## 16. Worker lifecycle and runtime roles

1. The application context starts, Flyway migrates the schema, and RabbitMQ topology is declared
   when messaging is enabled.
2. `WorkerRuntime` starts recovery, retry promotion, and retention cleanup on worker instances only.
3. With messaging disabled, it schedules the database polling loop. With messaging enabled, listener
   containers consume notifications instead and no polling loop starts.
4. In polling mode, `JobDispatcher` claims due jobs up to the available execution permits and submits
   them to the bounded `WorkerPool` (`concurrency` threads, `queue-capacity` waiting slots). In
   messaging mode, a notification claims one job and runs the handler synchronously on that consumer
   lane; concurrency equals `retrybox.worker.concurrency`, and one credit per consumer prevents extra
   notifications from piling up behind a slow handler. Listeners start only when
   `retrybox.worker.enabled=true`, so API-only instances never consume.
5. On shutdown, the worker stops accepting new work, listener containers get the shutdown grace
   period to finish in-flight handlers, the polling pool drains for `shutdown-grace` and then
   interrupts unfinished handlers, and maintenance tasks stop. Work that cannot finish is left to
   lease recovery.

Roles are configuration, not separate code:

| Role | Settings |
| --- | --- |
| API-only | `retrybox.worker.enabled=false` (HTTP and, when messaging is enabled, outbox publishing) |
| Worker-only | `retrybox.worker.enabled=true`, `spring.main.web-application-type=none` |
| All-in-one | defaults |

Worker and scheduler threads are daemon threads, so a handler that ignores interrupts cannot block
JVM exit.

## 17. Observability

`GET /api/system/status` gives the dashboard an operator-facing snapshot that is separate from
process readiness. Each probe fails softly, so one bad dependency never makes the whole endpoint
unavailable:

- `database` — `UP` or `DOWN` from a `SELECT 1` probe with a 2-second query timeout.
- `outbox` — `available`, unpublished count, and age of the oldest unpublished row in seconds. If the
  database is down, outbox reports unavailable without querying. The count and minimum timestamp come
  from one aggregate query.
- `broker` — `enabled`, `status` (`UP`, `DOWN`, or `DISABLED`), ready queue depth, consumer count, and
  dead-letter queue depth from AMQP management queue information.
- `worker` — `enabled`, `mode` (`MESSAGING`, `POLLING`, or `DISABLED`), `running`, `acceptingWork`,
  and the local `workerId`. `WorkerRuntime` implements `WorkerStatusProbe`;
  `RabbitBrokerStatusProbe` implements `BrokerStatusProbe` only when messaging is enabled. The worker
  snapshot describes only the responding process, so in split messaging deployments the dashboard
  uses `broker.consumers` to tell whether worker instances are connected.

`SystemStatusService` caches the assembled snapshot for `retrybox.status.cache-ttl` (default `3s`;
`0s` disables caching; negative values fail startup). The cache is lazy: the next request after expiry
refreshes it. Concurrent callers wait for one probe pass instead of running duplicates. The snapshot
is per instance, not a cluster-wide health check.

Readiness (`/actuator/health/readiness`) includes `readinessState` and `db`, so a container is not
reported ready while PostgreSQL is unreachable. The dashboard uses `/api/system/status` instead,
because an API-only container remains ready even when workers or RabbitMQ are unhealthy.

Micrometer metrics cover the main paths:

- Job counters: `retrybox.jobs.submitted{type}`, `retrybox.jobs.claimed{type}`,
  `retrybox.jobs.attempts{type,outcome}`, `retrybox.jobs.transitions{status}`,
  `retrybox.jobs.retries.scheduled{type}`, `retrybox.jobs.retries.promoted{type}`,
  `retrybox.jobs.dead{type}`.
- Failure and rejection counters: `retrybox.jobs.leases.expired{next_status}`,
  `retrybox.jobs.leases.lost`, `retrybox.jobs.stale.results`,
  `retrybox.jobs.execution.deadline.exceeded`, `retrybox.jobs.claims.rejected`,
  `retrybox.jobs.idempotency.replays`, `retrybox.jobs.idempotency.conflicts`, and
  `retrybox.jobs.submissions.rejected`.
- Execution timer: `retrybox.jobs.execution.duration{type,outcome}`.
- Messaging counters: `retrybox.outbox.published`, `retrybox.outbox.publish.failures`,
  `retrybox.messaging.notifications.consumed`, `retrybox.messaging.notifications.duplicate`,
  `retrybox.messaging.notifications.retried`, `retrybox.messaging.notifications.dead_lettered`, and
  `retrybox.messaging.notifications.poison`.
- Inventory gauges: `retrybox.jobs.inventory{status}` and
  `retrybox.jobs.oldest.pending.age.seconds`. When messaging is enabled,
  `MessagingInventoryMetrics` also registers `retrybox.outbox.pending` and
  `retrybox.messaging.queue.depth{queue="retrybox.jobs.ready|retrybox.jobs.dead"}`.

Prometheus exports dotted names with underscores, for example `retrybox_outbox_pending` and
`retrybox_messaging_queue_depth`. Queue depth comes from the broker's AMQP management extension, so
every instance reports the same shared value. The outbox gauge reads PostgreSQL and is
authoritative. If the broker or database cannot be reached while reading the messaging inventory
gauges, those gauges report `NaN` instead of failing the whole Prometheus scrape; use the failure
counters and logs to tell an outage from an empty queue.

Actuator exposes health, info, metrics, and Prometheus. The console log pattern includes job, worker,
and attempt fields; the `prod` profile writes ECS JSON and disables Swagger UI and API docs.

## 18. Failure behavior summary

| Failure | Outcome |
| --- | --- |
| Handler throws a transient exception | `RETRY_WAIT` with backoff until the budget is exhausted, then `DEAD` |
| Handler throws a permanent error or payload is invalid | `DEAD` immediately |
| No handler is registered | `DEAD` immediately |
| Worker crashes mid-handler | Lease expires; recovery resets to `PENDING` or `DEAD` |
| Worker pauses past its lease | Next heartbeat is fenced; late completion is rejected as stale |
| Worker cannot reach the database during renewal | Completion stays fenced; recovery reconciles after the outage |
| Handler ignores cancellation interrupt | Runs until the deadline; recovery resolves to `CANCELLED` if requested |
| Completion arrives after recovery | Fenced by claim generation; attempt marked `STALE` |
| Same idempotency key and same request | Original job returned, no duplicate |
| Same idempotency key and different request | `409` conflict |
| Database unavailable on an API request | `503` with `Retry-After` |
| RabbitMQ unavailable during publication | Outbox row backs off and is republished later |
| RabbitMQ unavailable while workers are idle | No execution until publication resumes; committed jobs stay in PostgreSQL |
| Notification redelivered after consumer crash | Targeted claim treats it as a duplicate; accepted without another attempt |
| Transient database failure in consumer | Broker delayed retry; lease recovery remains the backstop |
| Malformed or unknown-job notification | Discarded to the broker dead-letter queue |
| Notification delivery budget exhausted | Dead-lettered; lease recovery or manual republish repairs delivery |

## 19. Testing strategy

- **Unit tests:** state machine, retry policy, failure classification, canonical JSON and hashing,
  executor outcomes, execution policy ordering, fencing, consumer settlement decisions, outbox
  publication/backoff, status probes and cache expiry, retention batching and failure isolation, and
  dashboard helpers.
- **Repository integration tests:** priority claiming, targeted claiming, concurrent `SKIP LOCKED`
  claims, lease fencing, recovery outcomes, retry promotion, manual retry, idempotency uniqueness,
  tenant-scoped listing, outbox claiming/backoff, atomic job-plus-outbox writes, and dashboard queries.
- **Service integration tests:** submission, replay/conflict races, concurrent identical and
  conflicting submissions, admission, cancellation, and manual retry.
- **API integration tests:** status codes, headers, problem details, tenant isolation, deployment
  config, dashboard responses, and SSE job streams receiving lifecycle events through PostgreSQL
  notifications.
- **System status tests:** database-down probes, outbox backlog age, broker disabled/up/down
  snapshots, worker runtime modes, the combined outbox snapshot query, and cache expiry (API tests set
  `cache-ttl=0s` to observe live changes).
- **Retention tests:** bounded batch limits, separate age windows, disabled cleanup, and failure
  isolation per table; PostgreSQL integration tests prove only published outbox rows and events of
  terminal jobs older than the cutoff are deleted.
- **Execution integration tests:** real worker runtime completes jobs, invalid payloads go `DEAD`,
  concurrent jobs produce one attempt each, and worker concurrency never exceeds
  `retrybox.worker.concurrency`.
- **Demo tests:** the demo seeder replays the same nine scenarios idempotently, and the demo execution
  policy handles its hints only when enabled.
- **Consumer liveness test:** a long-running handler occupies one consumer lane while another lane
  drains quick jobs, proving notifications are not prefetched behind the blocked handler.
- **Messaging integration tests** against `rabbitmq:4.4.1-management-alpine`: outbox publication,
  duplicate notification handling, concurrent duplicate notifications for the same job, republication
  after a simulated crash, poison-message and unknown-job dead-lettering, broker stop/restart with
  outbox retention and automatic recovery, and two independent worker contexts completing each job
  once.
- **Distributed failure tests:** stopping a worker mid-handler while a second worker recovers the
  expired lease; the late result is fenced, the abandoned attempt is recorded, and the stopped worker
  can rejoin without replaying completed work. A process-restart test proves accepted jobs survive
  independent application starts.
- **Graceful shutdown test:** a draining worker finishes its in-flight job, stops claiming new work,
  and leaves work accepted during the drain in `PENDING` for the next worker to execute once.
- **Database outage test:** stopping PostgreSQL while the API runs. New submissions receive `503`
  with `Retry-After`, accepted jobs remain authoritative, and writes resume after restart without
  partial rows.
- **Load tests:** 100 simultaneous service submissions, 200 concurrent HTTP submissions executed once
  each by a bounded pool, and a test that checks the concurrency limit.
- **k6 load scenario (`load/k6/job-load.js`):** end-to-end HTTP submissions and terminal polling
  against the Compose stack, with p95 submission and completion thresholds.
- **ArchUnit:** dependency directions and cycle freedom.

The suite is self-contained: Testcontainers starts the same PostgreSQL and RabbitMQ images used by
`compose.yaml` (`postgres:19-alpine3.25` and `rabbitmq:4.4.1-management-alpine`). Tests that do not
need a broker disable messaging; API-only and repository tests also disable the worker runtime.

## 20. Operational notes

### 20.1 Deployment shape

- Run at least one API role and one worker role when messaging is enabled. To scale workers, start
  more instances against the same database and broker.
- `compose.yaml` defines `postgres`, `rabbitmq`, `api`, `worker`, `dashboard`, `prometheus`, and
  `grafana`. The API and worker share the image built from `Dockerfile`; the API sets
  `RETRYBOX_WORKER_ENABLED=false`, and the worker starts with `spring.main.web-application-type=none`.
  The `worker` service has no fixed `container_name`, so it can be scaled with `docker compose up -d
  --scale worker=2`.
- The `dashboard` container builds the SPA in `web/` and serves it with nginx on port 3000. nginx
  proxies `/api`, `/actuator`, and the Swagger paths to `api:8080`, so the browser sees one origin.
  The console has no authentication in v1; keep it on a trusted network.
- Prometheus (`9090`) scrapes `api:8080/actuator/prometheus` and loads `monitoring/prometheus/`.
  Grafana (`3001` on the host, `3000` in the container) reads provisioning from
  `monitoring/grafana/` and stores its state in a named volume.
- A prepared single-host AWS deployment kit lives in [`deploy/`](../deploy/README.md): Terraform for
  EC2, ECR, Elastic IP, and the GitHub OIDC role; `compose.prod.yaml`; a Caddy entrypoint; the
  instance rollout script; and `.github/workflows/deploy.yml`. Only Caddy publishes public 80/443;
  Prometheus, Grafana, and RabbitMQ management bind to loopback and are reached by SSM port
  forwarding. The deployment workflow is manual by default and automatic only when the repository
  variable `AWS_DEPLOY_ENABLED=true` is set. No AWS resources are provisioned by this repository.
- nginx disables proxy buffering and raises the read timeout to 1 hour for `/api/jobs/*/stream`, so
  SSE events and heartbeats reach the browser without waiting for a buffer. Each API instance opens
  one PostgreSQL `LISTEN` connection lazily when its first stream subscriber connects and reconnects
  with exponential backoff (1 second up to 30 seconds) if PostgreSQL restarts.
- A worker that cannot reach RabbitMQ cannot receive notifications, but it can still recover expired
  leases, promote retries, and run retention on schedule. Outbox events are published when
  connectivity returns.
- The dashboard loads `/api/config` once at startup and uses server-provided allowed tenants,
  `defaultTenant`, submission limits, and job-type templates instead of hardcoded lists. Requests for
  tenants outside `retrybox.tenants.allowed` get `400`.
- Local Compose enables demo mode (`RETRYBOX_DEMO_ENABLED=true`, `RETRYBOX_DEMO_TENANT=demo`) and
  sets `RETRYBOX_ALLOWED_TENANTS=demo` for the API and worker containers. Demo mode is off by default
  and in the `prod` profile; see section 20.8.

### 20.2 Signals and dashboards

Watch these before changing anything:

| Signal | Meaning | First action |
| --- | --- | --- |
| `retrybox.outbox.pending` rising | Publication is failing or slower than admission | Check broker reachability, `outbox_events.last_error`, publisher logs |
| `retrybox.messaging.queue.depth{queue="retrybox.jobs.ready"}` high | Workers cannot keep up or are down | Check worker health, consumer count, concurrency, handler latency |
| `retrybox.messaging.queue.depth{queue="retrybox.jobs.dead"}` rising | Poison or exhausted notifications | Inspect message payloads, job state, and consumer logs before replaying |
| `retrybox.jobs.oldest.pending.age.seconds` rising | Accepted work is waiting too long | Compare with outbox/queue depth and worker capacity |
| `retrybox.jobs.inventory{status="RUNNING"}` growing | Executions are stuck or leases are not expiring | Check worker heartbeats, database latency, recovery scheduler |
| `retrybox.jobs.stale.results` increasing | Late workers are being fenced | Expected during worker loss; investigate if sustained |

Prometheus exposes these as `retrybox_outbox_pending`,
`retrybox_messaging_queue_depth{queue="retrybox.jobs.ready"}`,
`retrybox_messaging_queue_depth{queue="retrybox.jobs.dead"}`,
`retrybox_jobs_oldest_pending_age_seconds`, `retrybox_jobs_inventory{status="RUNNING"}`, and other
inventory labels. The worker has no HTTP port in Compose, so Prometheus scrapes the API process;
the broker-backed gauges are shared state and stay accurate regardless of which process exposed
them.

Local Compose provisions Prometheus and Grafana under `monitoring/`:

- Prometheus scrapes `api:8080` every 15 seconds and evaluates
  `monitoring/prometheus/rules/retrybox.yml`. It exposes one alert,
  `RetryBoxDeadLetterQueueGrowing`, which fires when
  `retrybox_messaging_queue_depth{queue="retrybox.jobs.dead"} > 0` for 1 minute. Alert state is
  visible at `http://localhost:9090/alerts`. No Alertmanager or notification channel is configured.
- Grafana automatically loads the `retrybox-prometheus` datasource and one dashboard, **RetryBox
  Operations** (UID `retrybox-operations`), from `monitoring/grafana/`. It shows ready and
  dead-letter queue depth, pending outbox rows, oldest pending age, broker queue depths, and job
  inventory by status. Default local credentials are `admin` / `admin`.
- The [Runbook](RUNBOOK.md) covers stuck jobs, queue backlogs, and dead-letter queue growth.
  Observability signals and the provisioning layout are described in
  [OBSERVABILITY.md](OBSERVABILITY.md). CI validates the Prometheus config/rules, dashboard JSON,
  production Compose, Caddyfile, and Terraform.

### 20.3 Broker restart

1. Workers and publishers reconnect automatically; no manual restart is needed.
2. The outbox publisher retries with exponential backoff. Committed outbox rows remain in
   PostgreSQL, and accepted jobs stay `PENDING` until a notification is published.
3. After the broker returns, watch `retrybox.outbox.pending` fall and ready-queue depth move. A lost
   notification does not lose the job: lease recovery and the retry scheduler still work from
   PostgreSQL.
4. Durable quorum queues survive a normal broker restart with their volume. If the broker was
   recreated without its volume, the topology is redeclared but queued notifications are gone. Jobs
   whose outbox rows were already marked published will not be notified automatically. To recover,
   either run with database polling enabled to claim the remaining `PENDING` jobs, or republish
   `job.ready` notifications for their ids (duplicate notifications are safe). Do not delete outbox
   rows to "fix" this.

### 20.4 Worker loss

1. The lost worker stops renewing its lease. After `lease-duration`, `RecoveryScheduler` returns the
   job to `PENDING`, records the attempt as `ABANDONED`, and publishes a `LEASE_RECOVERED` outbox
   row.
2. If the old worker returns and tries to finish, its completion is fenced by `claim_generation` and
   recorded as stale. It cannot overwrite the recovered attempt.
3. Handlers must be idempotent because the recovered attempt can repeat an external side effect. Use
   the job id as the key with downstream systems.
4. Graceful shutdown releases in-flight claims when possible. A hard kill relies on lease recovery
   and may duplicate one attempt.
5. `scripts/drill-worker-kill.sh` reproduces this locally with two workers: it submits a long-running
   demo job, kills the owning worker container with `SIGKILL`, records the `ABANDONED` and
   `SUCCEEDED` attempts plus `LEASE_EXPIRED` event, restarts the killed worker, and confirms the
   completed job is not replayed. The [incident report](INCIDENT_REPORT.md) records a real local
   drill run.

### 20.5 Dead-letter queue

A message in `retrybox.jobs.dead` is a notification that could not be processed, not a dead job. The
job itself is still authoritative in PostgreSQL. `RetryBoxDeadLetterQueueGrowing` fires after the
queue depth has been greater than zero for 1 minute; see the [Runbook](RUNBOOK.md#dead-letter-queue-growing)
for inspection and recovery commands. To recover:

1. Inspect the message and the matching job row, attempts, and events.
2. Fix the cause (unknown job, malformed publisher, persistent consumer infrastructure failure).
3. Republish a `job.ready` message for the job id. If the job was `RUNNING` or `RETRY_WAIT`, lease
   recovery or retry promotion will also create a new outbox event. Duplicate notifications are safe.
4. Purge only messages you have investigated. The dead-letter queue is not a substitute for checking
   job state.

### 20.6 Retention cleanup

Worker instances run `RetentionScheduler`, which deletes aged append-only history in bounded batches
(`retrybox.retention.*`):

| Setting | Default | Meaning |
| --- | --- | --- |
| `enabled` | `true` | Turn the background sweep on or off |
| `sweep-interval` | `1h` | Delay between sweeps |
| `outbox-published-age` | `30d` | Delete published outbox rows older than this |
| `terminal-event-age` | `30d` | Delete events of terminal jobs completed before this age |
| `batch-size` | `1000` | Maximum rows per delete statement |
| `max-batches-per-run` | `10` | Maximum batches per table in one sweep |

Each batch locks at most `batch-size` candidate rows with `FOR UPDATE SKIP LOCKED` and deletes them
in one statement. Cleanup skips locked rows rather than waiting for them, so multiple workers can
sweep at the same time. Outbox cleanup always requires `published_at IS NOT NULL` and
`published_at < cutoff`. Unpublished rows are durable delivery intents and are never removed. Event
cleanup joins the job row and deletes only events where the job is `COMPLETED`, `DEAD`, or `CANCELLED`,
the job has `completed_at < cutoff`, and the event has `occurred_at < cutoff`. Active jobs keep their
full timeline, and recent terminal jobs stay inspectable. Jobs and attempts are never deleted.

A database failure stops that table's sweep for the run and is logged; the next scheduled sweep
retries. A failed or slow publish can leave old unpublished rows, which is intentional and is a
signal to investigate through `retrybox.outbox.pending`. Also remember that database-polling mode
writes outbox rows even though no publisher runs; those rows stay unpublished and are not removed by
retention, so a long-running polling deployment needs a separate cleanup plan for them.

The broker dead-letter queue needs its own retention or manual review policy. Quorum queues do not
expire messages by default, so an unreviewed dead-letter queue grows without bound.

### 20.7 Priority

Priority affects only claim order in database-polling mode. In messaging mode the ready queue is
FIFO and priority metadata does not reorder notifications. Even in polling mode, concurrent worker
lanes can finish jobs out of order. See section 6.1 for the fairness reason and when to disable
messaging.

### 20.8 Demo mode

Demo mode is opt-in and meant for local use, screenshots, and UI evaluation. It is controlled by
`retrybox.demo.enabled` (default `false`) and `retrybox.demo.tenant` (default `demo`). `compose.yaml`
turns it on for the API and worker containers; the `prod` profile sets it to false. Startup
validation requires the demo tenant to be in `retrybox.tenants.allowed` when demo mode is enabled
and rejects `retrybox.demo.enabled=true` when the `prod` profile is active.

- `DemoDataSeeder` runs only when demo mode is enabled. The prepared AWS deployment kit defaults
  `demo_enabled` to true so a live demo has a populated dashboard and a long-running job for the
  failure drill; set it to false for a real deployment. It submits nine scenarios for the demo
  tenant through `JobService`: three quick completed jobs (email, report, file), a long-running file
  job (about 7 minutes), a retry-wait report that fails once then succeeds, a dead job
  (`maxAttempts: 1`), two future-scheduled pending jobs (7 days and 30 days out), and a cancelled
  job. Each scenario uses a deterministic idempotency key and stable submission fields, so restarts
  and concurrent instances replay existing jobs instead of duplicating them. Seeding uses the normal
  submission, outbox, RabbitMQ, and worker path, so attempts, events, leases, and notifications are
  real.
- `DemoExecutionPolicy` lets demo payloads include a top-level `demo` object with `durationMs`,
  `failFirstAttempts`, and `permanentFailure`. It implements `JobExecutionPolicy`, is registered
  only when demo mode is enabled, and runs before the handler's own payload validation. Production
  handlers contain no demo branches. When demo mode is disabled, the bean is absent and a payload
  containing a `demo` key is handled like any other payload.
- The dashboard shows a "Demo simulator enabled" badge in its System card when `demoMode` is true.

Demo mode never bypasses the state machine or inserts rows directly. Jobs stay in the demo tenant
until its data is removed (for example `docker compose down -v`).
