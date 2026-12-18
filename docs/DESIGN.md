# RetryBox design

## 1. Scope

RetryBox accepts background jobs over HTTP, stores them in PostgreSQL, executes them with a bounded
worker pool, and exposes their lifecycle for inspection and control. Stage 2 keeps the modular
monolith and adds a transactional outbox plus RabbitMQ so API instances and independent worker
instances can be deployed separately. PostgreSQL remains the system of record; RabbitMQ carries only
short-lived "job ready" notifications.

The reliability contract is **at-least-once execution with idempotent handlers**. A handler may run
more than once when a worker crashes, a lease expires, a completion is fenced, or a notification is
redelivered. Handlers must make their side effects idempotent, using the job id as the idempotency
key.

## 2. Runtime topology

```
   HTTP clients
        │
        ▼
┌──────────────────────┐          ┌──────────────────────────────┐
│ API role             │          │ Worker role (1..N)           │
│ JobController        │          │ JobMessageConsumer           │
│ JobService           │          │ JobExecutor / JobDispatcher  │
│ OutboxPublisher      │          │ Recovery / RetryScheduler    │
└──────────┬───────────┘          │ OutboxPublisher              │
           │                      └──────────┬───────────────────┘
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

All roles use the same `JobRepository` and the same artifact. An API-only instance sets
`retrybox.worker.enabled=false`; it still runs the outbox publisher because it accepts new jobs. A
worker instance enables the worker runtime, consumes the ready queue, and publishes notifications
created by retry promotion and lease recovery. A single all-in-one instance runs both roles.

## 3. Module responsibilities

| Package | Responsibility |
| --- | --- |
| `api` | HTTP contract, DTOs, tenant header, RFC 9457 problem details |
| `job` | Repository port, filters and pagination for the job core |
| `job.domain` | Framework-free job records, status/type enums, state machine, domain exceptions |
| `job.application` | Submission, admission, cancellation, metrics, application exceptions and commands |
| `outbox` | Outbox event model, repository contract, notification event factory |
| `messaging` | RabbitMQ topology, publication, consumption, delivery metrics |
| `execution` | Handler contract, registry, execution policy hook, dispatcher, worker pool, execution and outcome recording |
| `retry` | Failure classification, backoff policy, promotion of due retries |
| `recovery` | Lease heartbeat, cancellation delivery, expired-lease sweeping |
| `maintenance` | Bounded background retention cleanup for aged outbox rows and terminal job events |
| `persistence` | All SQL and row mapping, including the outbox and retention deletes |
| `observability` | Database availability, job inventory gauges, and independent system status probes |
| `platform` | JSON canonicalization, hashing, payload validation helpers, tenant allowlist access |
| `config` | Typed properties, deployment limits, scheduler, clock, worker identity, OpenAPI |
| `demo` | Opt-in demo seeder, disabled by default |

ArchUnit enforces that the `job` core does not depend on adapters, that `job.domain` is independent
of `job.application` and the repository port, that `api` does not reach into persistence or execution
internals, and that module slices are cycle-free.

The operator console in `web/` is a separate React SPA. It consumes only the tenant-scoped HTTP API
and is deployed as a static nginx container, so it adds no server-side state or CORS surface.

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

Events share the transaction of the state change they describe. Outbox rows do too.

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
```

`ix_outbox_dispatch` is partial so published history does not slow down the dispatcher. The aggregate
index supports inspection of the notification trail for a job.

`V3__add_dashboard_indexes.sql` adds tenant/status, event-time, and attempt-finish indexes for the
dashboard queries. `V4__notify_job_changes.sql` adds an `AFTER INSERT` trigger on `job_events` that
calls `pg_notify('retrybox_job_events', ...)` with the event id, tenant id, job id, event type,
previous/new state, and timestamp. This notification is only for live dashboard streams, not job
dispatch; workers still claim jobs through the database queue or RabbitMQ.

`V5__add_retention_indexes.sql` adds a partial index on `outbox_events (published_at)` for published
rows so the retention sweep finds aged rows without scanning unpublished delivery intents. The
existing `job_events (occurred_at)` index from `V3` serves the terminal-event sweep.

## 6. Claiming

A worker claims at most one job per database transaction. The database-polling dispatcher uses:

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

When messaging is enabled, the worker does not run the database-polling loop. A notification instead
performs a targeted claim by id:

```sql
UPDATE jobs
SET status = 'RUNNING',
    locked_by = :workerId,
    lease_expires_at = :leaseUntil,
    started_at = COALESCE(started_at, :now),
    attempt_count = attempt_count + 1,
    claim_generation = claim_generation + 1,
    version = version + 1
WHERE id = :jobId
  AND status = 'PENDING'
  AND next_execution_at <= :now
  AND attempt_count < max_attempts
RETURNING *;
```

The same fencing, attempt history, and lease rules apply. The predicate is what makes duplicate
notifications harmless: only one consumer can move the job out of `PENDING`.

### 6.1 Priority and ordering

`priority` is stored on every job and is always available in the API and schema. In database-polling
mode, the claim query orders candidates by `priority ASC, next_execution_at ASC, created_at ASC`, so
lower numeric values are claimed first and priority acts as a global ordering key.

In messaging mode, workers do not scan the jobs table. A notification targets one job id and is
delivered through the single FIFO ready queue `retrybox.jobs.ready`; consequently, broker delivery
order is publication order, not priority order. Priority remains a durable attribute and is still
respected by any database-polling deployment, but it does **not** reorder RabbitMQ notifications.
Running more than one consumer also means execution order is not guaranteed even for equal
priorities.

This is a deliberate Stage 2 limitation. Strict priority in messaging mode would require either one
queue and consumer set per priority band or a scheduler that holds lower-priority notifications
until higher-priority work is empty. Both approaches add starvation and fairness problems: a
continuous stream of high-priority work can permanently defer lower priorities. A production
extension should use a small number of priority bands with reserved consumer capacity and an aging
rule, not unbounded strict priority. Until then, deployments that require strict priority ordering
should disable messaging and use the database-polling worker mode.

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

The job becomes `RETRY_WAIT` with `next_execution_at = now + delay`. The `RetryScheduler` promotes
due jobs to `PENDING` in a transaction that also inserts a `RETRY_PROMOTED` outbox row. A permanent
failure or exhausted budget moves the job directly to `DEAD`.

Retry policy is configurable per job type. `retrybox.retry` defines the global baseline and
`retrybox.retry.policies.<job-type>` overrides any subset of `initial-delay`, `max-delay`,
`multiplier`, `jitter`, and `default-max-attempts`. Unset fields inherit the global value, so a
deployment can give `EMAIL_NOTIFICATION` a longer delivery window while leaving
`REPORT_GENERATION` on a short, expensive-operation budget. The type-specific
`default-max-attempts` is also applied when a submission omits `maxAttempts`; an explicit request
still wins. Startup validation rejects a type policy whose initial delay exceeds its maximum, whose
multiplier is below `1.0`, whose jitter is outside `[0, 1]`, or whose attempt budget exceeds
`retrybox.retry.max-allowed-attempts`.

The PostgreSQL-backed scheduler remains the only application-level retry scheduler. RabbitMQ delayed
retry is a transport mechanism for notifications that could not be processed, not a replacement for
job retry policy.

## 9. Recovery

`RecoveryScheduler` periodically selects expired `RUNNING` jobs with `FOR UPDATE SKIP LOCKED` and, per
job, in a transaction:

- cancellation requested → `CANCELLED`
- attempts exhausted → `DEAD`
- otherwise → `PENDING` with `next_execution_at = now`, plus a `LEASE_RECOVERED` outbox row

Recovery increments `claim_generation`, clears ownership/lease fields, sets `completed_at` for
terminal outcomes, closes the abandoned attempt, and appends `LEASE_EXPIRED`. The generation increment
fences the previous worker even if it is still alive. Recovery only runs on worker instances.

## 10. Transactional outbox

### 10.1 Atomicity

A job becomes claimable and a notification intent must become durable together. The following
transitions insert an `outbox_events` row in the same database transaction as the state change:

| Transition | Reason |
| --- | --- |
| Submission | `SUBMITTED` |
| Claim release | `CLAIM_RELEASED` |
| Lease recovery to `PENDING` | `LEASE_RECOVERED` |
| Retry promotion | `RETRY_PROMOTED` |
| Manual retry | `MANUAL_RETRY` |

A deferred notification observed by a consumer (a notification that arrived before the job's
scheduled time) is also recorded as `DEFERRED_NOTIFICATION` with `available_at` set to the job's
execution time.

If the job transaction rolls back, the outbox row rolls back with it. If it commits, the notification
intent survives broker outages and process crashes.

### 10.2 Publication

`OutboxPublisherRuntime` schedules `OutboxPublisher` on every role while messaging is enabled.
Each cycle:

1. Claims a batch of due rows (`published_at IS NULL`, `available_at <= now`,
   `next_attempt_at <= now`) ordered by `available_at`, `created_at`.
2. Sets a publisher lease in `next_attempt_at` and increments `attempts`, so two publishers do not
   repeatedly publish the same row and a crashed publisher releases its rows after the lease.
3. Publishes a persistent JSON message with `messageId` equal to the outbox event id.
4. Waits for broker settlement up to `publish-confirm-timeout`.
5. Marks the row `published_at` only after acceptance.
6. On failure, records the error, schedules exponential backoff
   (`publish-initial-backoff` doubling to `publish-max-backoff`), and defers the rest of the claimed
   batch so a broker outage does not consume every row's retry budget.

A crash after broker acceptance but before `markPublished` republishes the row later. This is
intentional: publication is at-least-once, and the consumer's targeted claim prevents duplicate
execution.

### 10.3 Message shape

```json
{
  "eventId": "b5c7...",
  "jobId": "0f31...",
  "eventType": "JOB_READY",
  "occurredAt": "2026-12-12T11:30:00Z"
}
```

The consumer needs only `jobId`. The other fields support tracing and broker inspection. The database
payload (type, tenant, reason) is stored in `outbox_events.payload` for audit.

## 11. RabbitMQ topology and delivery semantics

### 11.1 Topology

| Resource | Kind | Purpose |
| --- | --- | --- |
| `retrybox.jobs` | durable direct exchange | Accepts `job.ready` publications |
| `retrybox.jobs.ready` | durable quorum queue | Work notifications, routing key `job.ready` |
| `retrybox.jobs.dlx` | durable direct exchange | Dead-letter routing |
| `retrybox.jobs.dead` | durable quorum queue | Poison and exhausted notifications |

The ready queue configures a delivery limit of `consumer-max-retries + 1`, a dead-letter exchange,
and a dead-letter routing key. Quorum queues provide durable replicated storage and broker-side
delayed retry. The listener uses manual settlement, no default requeue, `consumers-per-queue` equal
to worker concurrency, and `initial-credits` of 1 per consumer. Because handlers run synchronously
on the consumer lane, one credit means a busy lane receives no further notifications; a long job
cannot prefetch messages and block unrelated work behind it. Concurrency comes from the consumer
count (`retrybox.worker.concurrency`), not from prefetching.

The dead-letter queue is intentionally separate from application-level `DEAD` jobs. A dead-lettered
notification is an operational signal; the job itself remains in PostgreSQL and is recovered by its
lease or retry path.

### 11.2 Consumption and acknowledgment

A consumer handles a notification as follows:

1. If the worker runtime is not accepting work, requeue without touching the database.
2. Parse `jobId`. A malformed body is discarded to the dead-letter queue and counted as poison.
3. Call `claimById`. If the claim succeeds, execute the handler through the normal executor.
4. If the executor reports that the attempt outcome was persisted, accept the message.
5. If the job is no longer claimable:
   - unknown job → discard to the dead-letter queue;
   - not yet due → write a deferred outbox event and accept;
   - otherwise → treat as a duplicate, accept, and increment the duplicate counter.
6. If claiming or execution throws a transient infrastructure exception, use broker delayed retry
   with `consumer-retry-delay`.
7. When `deliveryCount >= consumer-max-retries`, discard to the dead-letter queue instead of
   retrying again.

`accept()` is sent only after the database records the outcome. A crash before settlement causes
redelivery, which is safe because `claimById` is atomic. A business failure is persisted as a failed
attempt and the next state (`RETRY_WAIT` or `DEAD`) before acknowledgment; it never reaches the
broker dead-letter queue.

### 11.3 Retry domains

There are three distinct retry mechanisms:

| Mechanism | Owns | Trigger |
| --- | --- | --- |
| Broker delayed retry | Notification delivery | Database/broker infrastructure failure in the consumer |
| PostgreSQL retry scheduler | Job execution | Handler failure classified as transient |
| Lease recovery | Abandoned executions | Worker crash, expired lease, lost heartbeat |

Keeping them separate means the attempt budget, backoff policy, and `job_events` trail stay
authoritative in PostgreSQL, while the broker absorbs transient transport failures without hot
loops.

## 12. Cancellation

| Current state | Behavior |
| --- | --- |
| `PENDING` / `RETRY_WAIT` | Conditional update to `CANCELLED`, `completed_at = now` |
| `RUNNING` | Set `cancel_requested_at` once; heartbeat interrupts handler; executor records outcome |
| `COMPLETED` / `DEAD` / `CANCELLED` | `409 Conflict` |

If a `RUNNING` job's lease expires with a cancellation request, recovery resolves it to `CANCELLED`
rather than scheduling another attempt. Repeated cancellation requests for a running job are
idempotent and return the existing request timestamp.

## 13. Idempotent submission

`POST /api/jobs` accepts an optional `Idempotency-Key`. Uniqueness is per tenant.

1. Compute a SHA-256 hash over: tenant, type, canonical payload, schema version, priority, max
   attempts, and requested schedule.
2. If the key exists with the same hash, return the original job with `200` and
   `Idempotency-Replayed: true`.
3. If the key exists with a different hash, return `409` (`urn:retrybox:problem:idempotency-conflict`).
4. On a concurrent unique-key violation, re-read the winner and replay or conflict.

Canonical JSON sorts object keys recursively and preserves array order. PostgreSQL `JSONB` may
reformat the stored text representation; semantic JSON comparison is required by consumers.

## 14. API

Tenant-scoped endpoints use `X-Tenant-Id`, which must be a valid id in `retrybox.tenants.allowed`;
every query is tenant-scoped. The job stream also accepts the tenant as a validated `tenantId`
query parameter because browser `EventSource` cannot set custom headers; the header takes
precedence when both are present. `GET /api/config` and `GET /api/system/status` are
deployment-wide, read-only dashboard/operational endpoints and do not require a tenant header.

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
`maxPageSize`, `priorityMax`, `maxPendingPerTenant`, `supportedPayloadSchemaVersion`), the
`tenants` allowlist, `defaultTenant` (the first configured tenant), and the job-type catalog with
`type`, `label`, `description`, `defaultMaxAttempts`, `defaultPriority`, and a starter payload
`template` for each type. The dashboard fetches it before rendering so tenant choices, filters,
validation bounds, and templates stay aligned with server configuration.

`GET /api/system/status` returns `generatedAt`, `demoMode`, `database`, `outbox`, `broker`, and
`worker` snapshots as described in section 17. It returns `200` with degraded fields when a
dependency is down instead of failing the whole response.

The job stream verifies ownership before opening the emitter, sends a `ready` event, and then sends
`job-change` events for insertions into `job_events`. Each API instance subscribes to the PostgreSQL
channel on its first stream subscriber, so worker transitions from another process are visible. The
stream sends a keepalive comment every 20 seconds and closes after 30 minutes; the browser
`EventSource` reconnects automatically. Notifications are best-effort invalidation hints with no
replay, so the dashboard refetches the job, attempts, and events on every `ready` event and after
debounced `job-change` bursts, pauses polling only while the stream is live, and falls back to
polling whenever it is connecting, reconnecting, or unavailable.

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
| `400` | `validation-failed` / `invalid-request` | Invalid body, enum, JSON, tenant (including tenant outside `retrybox.tenants.allowed`), or page |
| `404` | `job-not-found` | Missing job or job in another tenant |
| `409` | `idempotency-conflict` | Same key, different request hash |
| `409` | `invalid-job-state` | Cancel/retry not allowed from current state |
| `409` | `concurrent-submission-conflict` | Lost a concurrent unique-key race |
| `429` | `admission-limit-exceeded` | Tenant pending limit reached |
| `503` | `database-unavailable` | Datastore temporarily unavailable |

The API exception handler is ordered ahead of Boot's default problem-details handler so these
contracts win.

## 15. Admission and validation

- Tenant id: `[A-Za-z0-9_-]{1,64}`.
- Tenant allowlist: every tenant-scoped request must use a tenant in `retrybox.tenants.allowed`
  (default `demo`; the first entry is the dashboard default). Startup rejects an empty allowlist or
  an invalid tenant id. Demo mode requires `retrybox.demo.tenant` (default `demo`) to appear in the
  allowlist.
- Idempotency key: at most 128 characters; blank is treated as absent.
- Canonical payload: at most `max-payload-bytes` (default 64 KiB).
- Priority: 0–1000.
- Max attempts: 1–`max-allowed-attempts`.
- Page size: 1–`max-page-size`.
- Schema version: exactly 1 in this deployment.
- Pending jobs per tenant: `max-pending-per-tenant` (default 10,000).

## 16. Worker lifecycle and runtime roles

1. Application context starts, Flyway migrates the schema, and RabbitMQ topology is declared when
   messaging is enabled.
2. `WorkerRuntime` starts recovery, retry promotion, and retention cleanup (worker role only).
3. With messaging disabled, it schedules the database poll loop. With messaging enabled, listener
   containers consume notifications instead; the polling loop is not started.
4. Each notification claims its job and submits the execution to the bounded pool. The listener
   container starts only when `retrybox.worker.enabled=true`, so API-only instances never consume.
5. On shutdown, listener containers stop accepting new notifications before the worker runtime
   drains, then maintenance tasks stop, idle workers are interrupted, and handlers get
   `shutdown-grace` to finish. Unfinished work is left to lease recovery.

Roles are configuration, not separate code:

| Role | Settings |
| --- | --- |
| API-only | `retrybox.worker.enabled=false`, messaging enabled |
| Worker-only | `retrybox.worker.enabled=true`, `spring.main.web-application-type=none` |
| All-in-one | defaults |

Worker threads and scheduler threads are daemon threads so a handler that ignores interrupts cannot
block JVM exit.

## 17. Observability

`GET /api/system/status` gives the dashboard an operator-facing snapshot that is independent of
process readiness. Each probe fails soft, so one unhealthy dependency never makes the whole
endpoint unavailable:

- `database` — `UP` or `DOWN` from a `SELECT 1` probe with a 2-second timeout.
- `outbox` — `available`, unpublished count, and age of the oldest unpublished row in seconds. The
  count and minimum timestamp come from one aggregate query rather than two separate scans.
- `broker` — `enabled`, `status` (`UP`, `DOWN`, or `DISABLED`), ready queue depth, consumer count,
  and dead-letter queue depth from AMQP management queue information.
- `worker` — `enabled`, `mode` (`MESSAGING`, `POLLING`, or `DISABLED`), `running`,
  `acceptingWork`, and the local `workerId`. `WorkerRuntime` implements `WorkerStatusProbe`;
  `RabbitBrokerStatusProbe` implements `BrokerStatusProbe` only when messaging is enabled. The
  worker snapshot describes only the responding process, so in split messaging deployments the
  dashboard uses `broker.consumers` to tell whether worker instances are connected.

`SystemStatusService` caches the assembled snapshot for `retrybox.status.cache-ttl` (default `3s`;
`0s` disables caching) and probes lazily on the next request after expiry. Concurrent callers share
one probe pass, so multiple open dashboard tabs do not multiply database and broker calls. The
snapshot is per instance and is not a cluster-wide health check.

Readiness (`/actuator/health/readiness`) includes `readinessState` and `db`, so a container is not
reported ready while PostgreSQL is unreachable. The dashboard uses `/api/system/status` rather than
readiness because API-only containers remain ready even when workers or RabbitMQ are unhealthy.

Micrometer counters/gauges cover submissions, completions by type/status/outcome, retries, dead
jobs, lease loss, stale results, deadline overruns, admission rejections, idempotent replays,
conflicts, and current job inventory by status. Messaging adds counters for outbox publications and
failures, consumed notifications, duplicate notifications, delayed retries, dead-lettered
notifications, and poison messages. `MessagingInventoryMetrics` adds scrape-time gauges for ready
queue depth, dead-letter queue depth, and unpublished outbox rows; `DatabaseAvailability` and
`JobInventoryMetrics` provide the remaining operational gauges.

Queue depth comes from the broker's AMQP management extension, so every instance reports the same
shared value. The outbox gauge reads PostgreSQL and is authoritative. If the broker or database
cannot be reached during a scrape, the affected gauge reports `NaN` instead of failing the whole
Prometheus endpoint; use the corresponding failure counters and logs to distinguish an outage from
an empty queue.

Actuator exposes health, info, metrics, and Prometheus. The console log pattern includes job, worker,
and attempt MDC-style fields; the `prod` profile emits ECS JSON.

## 18. Failure behavior summary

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
| RabbitMQ unavailable during publication | Outbox row backs off and is republished later |
| RabbitMQ unavailable while workers idle | No execution until publication resumes; committed jobs remain in PostgreSQL |
| Notification redelivered after consumer crash | Targeted claim is a duplicate; accepted without another attempt |
| Transient database failure in consumer | Broker delayed retry; lease recovery remains the backstop |
| Malformed or unknown-job notification | Discarded to the broker dead-letter queue |
| Notification delivery budget exhausted | Dead-lettered; lease recovery repairs the job state |

## 19. Testing strategy

- Unit tests: state machine, retry policy, failure classification, canonical JSON/hash, executor
  outcome resolution, policy hook ordering, and fencing behavior, consumer settlement decisions, and
  outbox publication behavior.
- Repository integration tests against `postgres:19-alpine3.25`: priority claiming, targeted
  claiming, concurrent `SKIP LOCKED` claims, lease fencing, recovery outcomes, retry promotion,
  manual retry, idempotency uniqueness, tenant-scoped listing, outbox claiming/backoff, and atomic
  job-plus-outbox writes.
- Service integration tests: submission, replay/conflict races, admission, cancellation, manual
  retry.
- API integration tests: contract statuses, headers, problem details, tenant isolation,
  deployment-config responses, and SSE job streams receiving lifecycle events through PostgreSQL
  notifications.
- System status tests: unit and API tests cover database-down probes, outbox backlog age, broker
  disabled/up/down snapshots, worker runtime modes without failing the status endpoint, the combined
  outbox snapshot query, and status cache expiry (API tests set `cache-ttl=0s` to observe live
  changes).
- Retention tests: unit tests cover bounded batch limits, separate age windows, disabled cleanup,
  and failure isolation per table; PostgreSQL integration tests prove only published outbox rows and
  events of terminal jobs older than the cutoff are deleted.
- Execution integration tests: real worker runtime completes jobs, invalid payloads go `DEAD`, and
  concurrent jobs produce one attempt each.
- Consumer liveness test: a long-running handler occupies one consumer lane while another lane
  drains quick jobs, proving notifications are not prefetched behind the blocked handler.
- Messaging integration tests against `rabbitmq:4.4.1-management-alpine`: outbox publication,
  duplicate notification handling, concurrent duplicate notifications for the same job, republication
  after a simulated crash, poison-message and unknown-job dead-lettering, broker stop/restart with
  outbox retention and automatic recovery, and two independent worker contexts completing every job
  exactly once.
- Distributed failure tests: a worker is stopped mid-handler while a second worker recovers the
  expired lease; the late result is fenced, the abandoned attempt is recorded, and the stopped worker
  can rejoin without replaying completed work. A separate process-restart test proves accepted jobs
  survive independent application starts.
- Graceful shutdown test: a draining worker finishes its in-flight job, stops claiming new work, and
  leaves work accepted during the drain in `PENDING` for the next worker to execute once.
- Database outage test: the PostgreSQL container is stopped while the API is running. New submissions
  receive `503` with `Retry-After`, previously accepted jobs remain authoritative, and writes resume
  after restart without partial rows.
- Concurrency and load tests: 100 simultaneous service submissions, 200 concurrent HTTP submissions
  executed exactly once by a bounded pool, and an explicit handler-instrumented proof that worker
  concurrency never exceeds `retrybox.worker.concurrency`.
- k6 load scenario (`load/k6/job-load.js`): end-to-end HTTP submissions and terminal polling against
  the Compose stack, with p95 submission and completion latency thresholds.
- ArchUnit: dependency directions and cycle freedom.

The suite is self-contained: Testcontainers starts the same PostgreSQL and RabbitMQ images used by
`compose.yaml`. Tests that do not need a broker disable messaging; API-only and repository tests also
disable the worker runtime.

## 20. Operational notes

### 20.1 Deployment shape

- Run at least one API role and one worker role when messaging is enabled. Scaling workers only
  requires starting more instances against the same database and broker.
- `compose.yaml` defines `postgres`, `rabbitmq`, `api`, `worker`, and `dashboard`. The API and worker
  share the image built from `Dockerfile`; the API sets `RETRYBOX_WORKER_ENABLED=false`, and the
  worker starts with `spring.main.web-application-type=none`.
- The `dashboard` container builds the SPA in `web/` and serves it with nginx on port 3000. nginx
  proxies `/api`, `/actuator`, and the Swagger paths to `api:8080`, so the browser sees one origin.
  The console is read-mostly and has no authentication in v1; keep it on a trusted network.
- nginx disables proxy buffering and raises the read timeout to 1 hour for `/api/jobs/*/stream`, so
  SSE heartbeats and lifecycle events reach the browser without waiting for a buffer to fill. The API
  opens one PostgreSQL `LISTEN` connection per instance lazily when its first job stream subscriber
  connects, and reconnects with exponential backoff if PostgreSQL restarts.
- A worker instance that cannot reach RabbitMQ cannot receive notifications, but it can still
  recover expired leases and promote retries on its recovery schedule; those events are published
  when connectivity returns.
- The dashboard fetches `/api/config` once at startup and uses the server-provided allowed
  tenants, `defaultTenant`, submission limits, and job-type templates instead of hardcoded lists.
  Requests for tenants outside `retrybox.tenants.allowed` are rejected with `400`.
- Local Compose enables demo mode (`RETRYBOX_DEMO_ENABLED=true`, `RETRYBOX_DEMO_TENANT=demo`) and
  sets `RETRYBOX_ALLOWED_TENANTS=demo` for the API and worker containers. Demo mode is off by
  default and in the `prod` profile; see section 20.8.

### 20.2 Signals and dashboards

Watch these before changing anything:

| Signal | Meaning | First action |
| --- | --- | --- |
| `retrybox.outbox.pending` rising | Publication is failing or slower than admission | Check broker reachability, `outbox_events.last_error`, publisher logs |
| `retrybox.messaging.queue.depth{queue="retrybox.jobs.ready"}` high | Workers cannot keep up or are down | Check worker health, consumer count, concurrency, handler latency |
| `retrybox.messaging.queue.depth{queue="retrybox.jobs.dead"}` rising | Poison or exhausted notifications | Inspect message payloads, job state, and consumer logs before replaying |
| `retrybox.jobs.oldest.pending.age.seconds` rising | Accepted work is waiting too long | Correlate with outbox/queue depth and worker capacity |
| `retrybox.jobs.inventory{status="RUNNING"}` growing | Executions are stuck or leases are not expiring | Check worker heartbeats, database latency, recovery scheduler |
| `retrybox.jobs.stale.results` increasing | Late workers are being fenced | Expected during worker loss; investigate if sustained |

### 20.3 Broker restart

1. Workers and publishers reconnect automatically; no manual restart is required.
2. The outbox publisher retries with exponential backoff. Committed outbox rows remain in
   PostgreSQL, and accepted jobs remain `PENDING` until a notification is published.
3. After the broker returns, watch `retrybox.outbox.pending` fall and ready-queue depth rise. A job
   is not lost if a notification is never delivered: lease recovery and the retry scheduler operate
   from PostgreSQL.
4. Durable quorum queues survive a broker restart. If the broker was recreated without its volume,
   the topology is redeclared but previously queued notifications are gone; PostgreSQL remains the
   source of truth, so restart workers or wait for recovery to republish claimable work. Do not
   delete outbox rows to "fix" this.

### 20.4 Worker loss

1. The lost worker stops renewing its lease. After `lease-duration`, `RecoveryScheduler` returns the
   job to `PENDING`, records the attempt as `ABANDONED`, and publishes a `LEASE_RECOVERED` outbox
   row.
2. If the old worker returns and tries to finish, its completion is fenced by `claim_generation` and
   recorded as stale. It cannot overwrite the recovered attempt.
3. Handlers must be idempotent because the recovered attempt can repeat an external side effect.
   Use the job id as the key with downstream systems.
4. Graceful shutdown releases in-flight claims when possible. A hard kill relies on lease recovery
   and may duplicate one attempt.

### 20.5 Dead-letter queue

A message in `retrybox.jobs.dead` is a notification that could not be processed, not a dead job.
The job itself remains authoritative in PostgreSQL. To recover:

1. Inspect the message and the corresponding job row, attempts, and events.
2. Fix the cause (unknown job, malformed publisher, persistent consumer infrastructure failure).
3. Republish a `job.ready` message for the job id, or rely on lease recovery/retry promotion to
   create a new outbox event. Duplicate notifications are safe.
4. Purge only messages that have been investigated; a dead-letter queue is not a substitute for job
   state reconciliation.

### 20.6 Retention cleanup

Worker instances run `RetentionScheduler`, which deletes aged append-only history in bounded batches
(`retrybox.retention.*`):

| Setting | Default | Meaning |
| --- | --- | --- |
| `enabled` | `true` | Turn the background sweep on or off |
| `sweep-interval` | `1h` | Delay between sweeps |
| `outbox-published-age` | `30d` | Delete published outbox rows older than this |
| `terminal-event-age` | `30d` | Delete job events for terminal jobs completed before this age |
| `batch-size` | `1000` | Maximum rows per delete statement |
| `max-batches-per-run` | `10` | Maximum batches per table in one sweep |

Each batch locks at most `batch-size` candidate rows with `FOR UPDATE SKIP LOCKED` and deletes them
in one statement, so cleanup never blocks claim or publication and multiple workers can sweep
concurrently. Outbox cleanup always requires `published_at IS NOT NULL`; unpublished rows are durable
delivery intents and are never removed. Job-event cleanup joins the job row and deletes only events
where the job is `COMPLETED`, `DEAD`, or `CANCELLED` and both the event and job completion are older
than the cutoff, so active jobs keep their full timeline and recent terminal jobs stay inspectable.
Jobs and attempts are not deleted.

A database failure stops the affected table's sweep and is logged; the next scheduled sweep retries.
A failed or slow outbox publish can still leave old unpublished rows, which is intentional and is a
signal to investigate via `retrybox.outbox.pending` rather than data to delete. Choose windows to
match the incident-investigation period and monitor table size and bloat.

The broker dead-letter queue should have its own retention or manual review policy. Quorum queues do
not expire messages by default, so an unreviewed dead-letter queue grows without bound.

### 20.7 Priority

Priority-driven ordering is guaranteed only in database-polling mode. In messaging mode the ready
queue is FIFO and priority metadata does not reorder notifications. See section 6.1 for the fairness
rationale and the conditions under which to disable messaging.

### 20.8 Demo mode

Demo mode is opt-in and meant for local use, screenshots, and UI evaluation. It is controlled by
`retrybox.demo.enabled` (default `false`) and `retrybox.demo.tenant` (default `demo`).
`compose.yaml` turns it on for the API and worker containers; the `prod` profile leaves it off.
Startup validation requires the demo tenant to be in `retrybox.tenants.allowed` when demo mode is
enabled and rejects `retrybox.demo.enabled=true` when the `prod` profile is active.

- `DemoDataSeeder` runs only when demo mode is enabled. It submits nine scenarios for the demo
  tenant through `JobService`: three quick completed jobs (email, report, file), a long-running
  file job (about 7 minutes), a retry-wait report that fails once and then succeeds, a dead job
  (`maxAttempts: 1`), two future-scheduled pending jobs, and a cancelled job. Every scenario uses a
  deterministic idempotency key and stable submission fields, so restarts and concurrent instances
  replay existing jobs instead of duplicating them. Seeding goes through the normal submission,
  outbox, RabbitMQ, and worker path, so attempts, events, leases, and notifications are real.
- `DemoExecutionPolicy` lets demo payloads include a top-level `demo` object with `durationMs`,
  `failFirstAttempts`, and `permanentFailure`. It is a `JobExecutionPolicy` bean registered only
  when demo mode is enabled and is invoked by `JobExecutor` before the job handler runs, so
  production handlers contain no demo-mode branches. When demo mode is disabled the bean is absent
  and a payload containing a `demo` key is handled like any other payload.
- These scenarios are visible in the dashboard, which shows a "Demo simulator enabled" badge in
  its System card when `demoMode` is true.

Demo mode never bypasses the state machine or inserts rows directly. Jobs remain in the demo tenant
until its data is removed (for example `docker compose down -v`).
