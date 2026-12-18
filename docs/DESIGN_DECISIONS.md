# Design decisions

RetryBox is built around a few simple rules:

- PostgreSQL is the source of truth. Jobs, attempts, events, and the outbox all live there.
- A worker must prove it still owns a job before it can change that job.
- Every change that makes a job runnable has a matching outbox record.
- RabbitMQ only wakes workers up. If the broker is down, work waits; it is not lost.
- Delivery is at least once. Handlers must be safe to run more than once.

The engine started as a PostgreSQL-only job system: claiming, leases, retries, recovery,
cancellation, and the API. RabbitMQ, the transactional outbox, and separate worker deployments were
added later without changing the database as the source of truth.

Each section below records one decision, why it was made, and what was rejected. They are short
architecture decision records (ADRs).

## ADR-001: PostgreSQL is both the queue and the system of record

**Status:** accepted.

**Decision.** Jobs, attempts, events, and outbox rows are stored in PostgreSQL. Workers claim jobs
with one atomic `UPDATE ... FROM (SELECT ... FOR UPDATE SKIP LOCKED)` statement, so two workers
cannot claim the same job.

**Why.** There is one system to back up, secure, monitor, and migrate. A job update, its attempt
record, and its lifecycle event commit together. If the transaction rolls back, none of them exist.

**Trade-offs.** Database polling adds latency, up to one poll interval. Work also stops while
PostgreSQL is unavailable.

**Rejected.** SQLite, because it lacks the same row-locking and production behavior. An in-memory
queue, because it loses accepted work on restart. RabbitMQ as the primary store, because it adds a
second consistency boundary before the engine is proven.

## ADR-002: One deployable application with explicit package boundaries

**Status:** accepted.

**Decision.** RetryBox is a modular monolith. Packages separate the API, job domain, job application
services, execution, retry, recovery, outbox, messaging, maintenance, persistence, observability,
platform, configuration, and demo code. ArchUnit rules enforce the important dependency directions,
including that the domain does not depend on application services or adapters.

**Why.** The domain and state machine can be tested without Spring or a database. The application
has one build, one migration history, and one configuration model. API and worker roles can still
run separately at runtime without splitting the codebase into services.

**Rejected.** Microservices from the start, because they add distributed transactions and operational
work before there is a scaling need. One flat package, because it hides the boundaries that make the
reliability model understandable.

## ADR-003: Spring JDBC with hand-written SQL instead of JPA

**Status:** accepted.

**Decision.** Persistence uses `JdbcClient` and explicit SQL. Claiming, lease renewal, completion,
recovery, and manual retry are conditional updates with clear predicates. Row mapping is explicit.

**Why.** Locking clauses, `SKIP LOCKED`, `RETURNING`, and fencing conditions stay visible in one
place. There is no hidden flush timing, dirty checking, or lazy loading to reason about.

**Trade-offs.** Schema changes need deliberate SQL and migration work.

**Rejected.** JPA/Hibernate, because the critical operations are set-based and guarded by predicates,
not entity lifecycle operations. A queue library, because it would hide the fencing and recovery
behavior this project exists to demonstrate.

## ADR-004: Leases and claim generations prevent two workers from owning a job

**Status:** accepted.

**Decision.** Claiming a job increments `claim_generation` and sets `locked_by` and
`lease_expires_at`. Every change to a running job must match the job id, `RUNNING` status, claim
generation, and worker id. A heartbeat renews the lease. If a lease expires, recovery resets the job
with a new generation. A late result from the old worker is rejected and recorded as stale.

**Why.** A paused process, a network partition, or a long database outage cannot commit a result
after another worker has taken over. Worker id alone is not enough, because a restarted worker could
reuse its id and commit old work.

**Trade-offs.** A handler cannot resume from the middle. If it loses its lease, the job runs again
from the start. Wall-clock execution is capped by `retrybox.worker.max-execution-time`.

**Rejected.** Fencing by worker id only, or by timestamp only, because both leave ambiguous cases. No
fencing at all, because recovery would create duplicate terminal writes and corrupt attempt history.

## ADR-005: Three active states plus clear terminal outcomes

**Status:** accepted.

**Decision.** A job is always in one of six states: `PENDING`, `RUNNING`, `RETRY_WAIT`, `COMPLETED`,
`DEAD`, or `CANCELLED`. A failed attempt is an attempt outcome, not a job state. `DEAD` is terminal
until an operator manually retries the job. A manual retry extends `max_attempts` and keeps the old
attempts and events.

**Why.** The status column answers one question: what may the scheduler do next? Separate attempt and
event tables keep a complete audit trail across retries.

**Details.** `completed_at` is set for every terminal state, including `DEAD` and `CANCELLED`.

## ADR-006: Cancellation is cooperative for running jobs

**Status:** accepted.

**Decision.** Cancelling a `PENDING` or `RETRY_WAIT` job moves it to `CANCELLED` immediately.
Cancelling a `RUNNING` job records `cancel_requested_at` and returns `202`. The next heartbeat sees
the request and interrupts the handler. The execution thread still records the outcome through the
normal fenced path. If an expired lease also has a cancellation request, recovery marks the job
`CANCELLED` instead of retrying it.

**Why.** Cancellation never races with an in-flight completion in a way that leaves a terminal state
without an attempt record.

**Trade-offs.** A handler that ignores interrupts can keep running until its execution deadline. The
state settles when the lease is recovered. Repeated cancel requests are idempotent while the job is
still `RUNNING` with the flag set.

## ADR-007: Retry classification is conservative by default

**Status:** accepted.

**Decision.** `PermanentJobException`, invalid handler payloads (`IllegalArgumentException`), and a
missing handler are permanent failures. `RetryableJobException` is explicitly transient. Any other
exception is treated as transient, so an unknown infrastructure failure uses the retry budget instead
of silently killing a job. Exhausted attempts and permanent failures move the job to `DEAD`.

Backoff is exponential with a multiplier, a maximum delay, and symmetric jitter. The delay for
attempt `n` is `min(initialDelay * multiplier^(n-1), maxDelay)`, multiplied by a random factor in
`[1-jitter, 1+jitter]`.

**Why.** A programming bug such as `IllegalArgumentException` should not retry forever, but a
provider outage should get a few chances. Handlers can choose the classification when they know
better.

## ADR-008: Idempotent submission uses canonical JSON and a request hash

**Status:** accepted.

**Decision.** `(tenant_id, idempotency_key)` is unique when the key is present. The request hash
covers tenant, job type, canonical payload, schema version, priority, max attempts, and requested
schedule. JSON object keys are sorted recursively; array order is kept. A repeated key with the same
hash returns the original job (`200`, `Idempotency-Replayed: true`). A repeated key with a different
hash returns `409`. A concurrent unique-key violation is resolved by re-reading the winning job.

**Why.** Client retries are safe even when the first response was lost. Formatting differences that
do not change JSON meaning do not create false conflicts.

**Details.** The payload is stored as canonical JSON in a `JSONB` column. PostgreSQL may reformat the
text, so consumers should compare JSON values, not bytes. Only payload schema version 1 is accepted.

## ADR-009: Worker threads are daemon threads with a graceful shutdown window

**Status:** accepted.

**Decision.** Scheduler and worker threads are daemon threads. Shutdown stops claiming new work and
stops maintenance tasks. Messaging listeners and the polling worker pool get `shutdown-grace` to
finish in-flight handlers, then unfinished work is interrupted. Anything left over is handled by
lease recovery.

**Why.** A stuck handler cannot prevent the JVM from stopping. A job may run again after shutdown,
which fits the at-least-once promise.

## ADR-010: Tenant identity is an API boundary, not authentication

**Status:** accepted.

**Decision.** Every tenant-scoped request requires `X-Tenant-Id`. All reads, writes, uniqueness
checks, and admission checks are scoped by tenant. The header must be a valid id and must appear in
`retrybox.tenants.allowed`.

**Why.** Cross-tenant access is prevented by query predicates, not by client-side filtering.

**Important.** In production, an authenticating gateway must derive the tenant from a verified
principal and overwrite the header. A client-supplied header is not authorization on its own.
Admission controls also limit pending jobs per tenant and payload size per request.

**Rejected.** Trusting a client-supplied header for access control, and filtering tenant data only in
the dashboard.

## ADR-011: Observability is part of the execution path

**Status:** accepted.

**Decision.** Submission, claims, attempts, transitions, retries, dead jobs, lease loss, stale
results, execution deadlines, and admission rejections are counted with Micrometer. State changes
append to `job_events`; attempts append to `job_attempts`. Logs use structured fields for job id,
worker id, attempt number, status, and duration. The `prod` profile writes ECS JSON logs and disables
Swagger UI.

**Why.** An incident can be reconstructed from the event trail, not only from logs. Metrics stay
low-cardinality: job type, outcome, and status tags, never job id.

**Trade-offs.** The event and attempt tables grow with execution volume. Events of terminal jobs are
pruned after a bounded retention window (ADR-023); jobs and attempt history stay for inspection.

## ADR-012: Separate messaging layer without changing the correctness model

**Status:** accepted and implemented.

**Decision.** RabbitMQ, a transactional outbox, and independent API and worker deployments are
layered onto the same engine. PostgreSQL remains the source of truth. Messaging only provides fast
wake-up delivery. API-only instances run with `retrybox.worker.enabled=false`; worker instances
consume notifications and run recovery, retry promotion, and retention. The broker never owns job
state.

**Why.** The original guarantees still hold with multiple workers: atomic claim, fencing, and
recovery. The outbox is an additive Flyway migration. Losing the broker delays work instead of
dropping it, because unpublished rows stay in the outbox.

**Note.** Messaging is optional. With `retrybox.messaging.enabled=false`, workers poll PostgreSQL;
outbox rows are still written by job transactions but no publisher runs.

## ADR-013: Transactional outbox for reliable publication

**Status:** accepted.

**Context.** Updating a job and publishing a RabbitMQ message are two separate systems. A dual write
can lose a notification if the database commits and the broker publish fails, or publish a
notification for a transaction that later rolls back.

**Decision.** Every transition that makes a job claimable inserts an `outbox_events` row in the same
database transaction as the job update. This covers submission, retry promotion, manual retry, claim
release, lease recovery back to `PENDING`, and deferred notifications that arrive early.
`OutboxPublisher` claims due rows with `FOR UPDATE SKIP LOCKED` and a publisher lease, publishes
outside the transaction, waits for broker settlement, and only then marks the row published.
Failures back off exponentially. Every role runs the publisher when messaging is enabled.

**Why.** A committed job always has a durable notification intent. A rolled-back job never emits
one. A crash after broker acceptance but before `markPublished` publishes the row again. Duplicate
notifications are expected and harmless because consumption claims the job idempotently.

**Trade-offs.** Publication is at least once, never exactly once. The outbox table grows with
accepted work; published rows older than the retention window are deleted by a bounded background
sweep (ADR-023), while unpublished rows are never deleted. In polling mode no publisher runs, so
unpublished rows are not cleaned up by retention.

**Rejected.** Publishing inside the job transaction, because RabbitMQ is not transactional with
PostgreSQL. Polling PostgreSQL for due jobs only, because it adds up to a poll interval of latency
and keeps every worker scanning the table. Change data capture, because it is operationally heavier
than this stage requires.

## ADR-014: A small RabbitMQ topology on the AMQP 1.0 client

**Status:** accepted.

**Decision.** The transport is RabbitMQ 4.4 with Boot 4's AMQP 1.0 starter
(`spring-boot-starter-amqp-rabbitmq`). The topology is a durable direct exchange and a durable quorum
ready queue. Messages are persistent and published with settlement confirmation. Consumers use manual
settlement, one initial credit per consumer, one consumer slot per worker thread, and a quorum
delivery limit as a broker-side backstop. Rejected messages go through a durable dead-letter exchange
to a separate durable quorum dead-letter queue.

**Why.** Quorum queues provide durable, replicated delivery and broker-side delayed retry. Publisher
confirms make broker acceptance the boundary before an outbox row is cleared. The dead-letter queue
is separate from application-level `DEAD` jobs, which stay in PostgreSQL. One credit per consumer
stops a slow handler on one lane from pulling more notifications that sit unacknowledged behind it
while other lanes are idle. Concurrency comes from the number of consumer slots
(`retrybox.worker.concurrency`).

**Rejected.** Classic queues, because they lack quorum delivery limits and quorum delayed retry. A
separate retry queue with a TTL and dead-letter loop, because it adds topology and another place to
inspect retry state. Auto-acknowledgment, because it would drop notifications when a consumer
crashes. The older `spring.rabbitmq.*` client path, because Boot 4.2's AMQP starter uses AMQP 1.0 and
`spring.amqp.rabbitmq.*`.

## ADR-015: Idempotent consumption and separate retry domains

**Status:** accepted.

**Decision.** A consumer parses the notification, checks the worker lifecycle state, and calls
`claimById` for the referenced job. Claiming still uses the atomic, fenced database update, so a
duplicate notification cannot start a second attempt. Notifications for completed jobs are
acknowledged. A notification for a job that is not due yet is re-emitted through the outbox at the
job's execution time. Unknown or malformed notifications go to the dead-letter queue.

Transport failures use `Consumer.Context.delayedRetry` with a bounded delivery budget, then move to
the dead-letter queue. Business failures are written to PostgreSQL as attempt outcomes and the next
job state, then acknowledged. The PostgreSQL retry scheduler remains the only retry scheduler for
job execution.

**Why.** Duplicate delivery is normal and does not duplicate execution. A database outage does not
create an unbounded redelivery loop. Broker retries and job retries stay separate: the broker retries
delivery, the database retries execution.

**Trade-offs.** Handlers still need idempotent side effects, because a worker can crash after
committing a result but before acknowledging the notification.

**Rejected.** Exactly-once consumption, because it is impossible across PostgreSQL and RabbitMQ
without distributed transactions or a deduplication store. Immediate requeue on every failure,
because it creates hot loops during an outage. Retrying business failures through the broker, because
it splits retry policy across two systems and hides attempts from `job_attempts`.

## ADR-016: Separate API and worker roles without extracting services

**Status:** accepted.

**Decision.** API and worker responsibilities are separated by configuration in the same artifact.
`retrybox.worker.enabled=false` starts an API-only instance with HTTP endpoints and, when messaging
is enabled, the outbox publisher. It has no execution, recovery, retry promotion, or retention. A
worker instance enables the worker runtime and can disable its web server. Listener containers start
only for workers. Messaging listeners and the polling worker pool each get the shutdown grace period
to finish handlers.

**Why.** Multiple workers can run against one database and one broker with independent concurrency.
Scaling is a deployment concern, not a code change. The project keeps one build, one migration
history, and one configuration model.

**Future.** Extracting physical services is still possible later, once independent scaling or
failure isolation is actually needed.

## ADR-017: FIFO delivery in messaging mode instead of strict priority ordering

**Status:** accepted.

**Decision.** Messaging uses one FIFO ready queue per deployment. Job priority remains in PostgreSQL
and controls claim order in database-polling mode, but it does not reorder RabbitMQ notifications.
Workers claim only the notified job id, so dispatch order is broker delivery order. Concurrent
consumers further loosen execution order.

**Why.** Delivery is predictable and fair. Sustained high-priority traffic cannot starve
low-priority work, and there are no empty priority queues or reserved consumers to operate.

**Trade-offs.** Deployments that want claims to follow priority order must disable messaging and use
the database-polling worker, where the claim query orders by priority, due time, and creation time.
Even then, concurrent worker lanes can finish jobs out of order. Priority remains a durable job
attribute for future scheduling strategies.

**Rejected.** One queue and consumer set per priority band, because it multiplies topology, reserves
idle capacity, and still needs an aging rule to prevent starvation. A scheduler that delays
low-priority notifications, because it adds a second scheduling authority beside the PostgreSQL
retry scheduler and complicates recovery. Client-side reordering, because RabbitMQ delivers from a
queue in FIFO order and buffering acknowledged work would weaken backpressure.

## ADR-018: Read-only dashboard reads behind a separate web container

**Status:** accepted.

**Decision.** The operator console is a React single-page app in `web/`, built with Vite and
shadcn/ui on a neutral palette. It talks only to the existing HTTP API. Two read-only
endpoints back its overview screen: `GET /api/dashboard/summary` (status counts, due-backlog age,
windowed lifecycle counts, and server limits) and `GET /api/dashboard/activity?hours=1..168`
(zero-filled hourly buckets). nginx serves the SPA in Compose and proxies API paths to `api:8080`, so
the browser has one origin. There are no dashboard write endpoints; the console reuses the job
endpoints for submit, cancel, and retry.

**Update: server-driven configuration.** The console loads `GET /api/config` once at startup for the
allowed tenants and default tenant, effective submission limits, and the job-type catalog with
starter payload templates. Tenant and type lists are not hardcoded in the SPA, and tenant-scoped
requests must use a tenant from `retrybox.tenants.allowed`. The endpoint is read-only and part of the
same internal, unauthenticated v1 surface.

**Why.** Operators need one place to see backlog health and job history without assembling curl
commands. A separate static container keeps the API image and CORS model unchanged. The read model
lives in the existing repository layer, so tenant scoping and indexes stay in one codebase.

**Trade-offs.** The dashboard is another deployment artifact and has its own lint, type, and test
gates. Overview, lists, and summaries poll on an interval; job detail adds a tenant-scoped SSE stream
(ADR-019) while keeping polling as a fallback. Polling most views keeps the read path simple and
avoids idle connections. The activity query reads the event time range, so `V3` adds indexes for
tenant/status and event-time access.

**Security.** V1 has no authentication and is meant for trusted internal networks. `X-Tenant-Id`
remains a routing and isolation boundary, not authorization. Payloads are shown as inert JSON and
never evaluated.

**Rejected.** Server-rendered pages, because the project has no template stack and the console is
client-interactive. Adding CORS so the SPA could call the API cross-origin, because same-origin
nginx proxying needs no relaxation. A mutation-specific dashboard API, because the job endpoints
already expose the required commands with idempotency and state validation.

## ADR-019: Server-sent events for job detail with polling fallback

**Status:** accepted.

**Decision.** Live updates are limited to the open job detail view. `GET /api/jobs/{id}/stream`
checks that the job belongs to the tenant, then opens an `SseEmitter` that immediately sends a `ready`
event and forwards `job-change` events for lifecycle changes. A PostgreSQL `AFTER INSERT` trigger on
`job_events` calls `pg_notify` with the event and tenant details; each API instance listens on that
channel while it has stream subscribers. Because browser `EventSource` cannot set `X-Tenant-Id`, the
stream also accepts a validated `tenantId` query parameter, while the header wins when present. The
server sends keepalive comments every 20 seconds and closes emitters after 30 minutes; `EventSource`
reconnects automatically. The client refetches the job, attempts, and events on every `ready` event
and after debounced `job-change` bursts, pausing polling only while the stream is live and resuming
it whenever the stream is connecting, reconnecting, or unavailable.

**Why.** SSE is a one-way HTTP stream that fits invalidation-style updates, reconnects on its own,
and needs no WebSocket upgrade or session state. PostgreSQL LISTEN/NOTIFY crosses API and worker
process boundaries without adding another broker topic or using the RabbitMQ job queue for dashboard
traffic. Delivering notifications through the database trigger means worker transitions are seen even
though workers run in separate processes. Polling remains the fallback and reconciliation path, and
refetching on every `ready` event covers changes missed while disconnected.

**Trade-offs.** Each API instance with an active stream holds one extra PostgreSQL connection for
`LISTEN`, opened lazily on the first subscriber. Notifications are at-most-once and carry no replay;
missed changes are reconciled when the client refetches. The tenant id appears in the SSE query
string and access logs, which is acceptable only because the console is internal and v1 has no
authentication. Proxy buffering must stay off and proxy read timeouts must exceed the heartbeat
interval. The stream does not support `Last-Event-ID` replay or multi-job subscriptions.

**Rejected.** WebSockets, because updates are one-way and SSE needs no custom protocol or connection
state. Polling all views faster, because it adds load without matching the latency of pushed job
changes. An in-memory API event bus, because worker transitions commit in another process. A RabbitMQ
topic for dashboard updates, because the broker queue is reserved for waking workers. PostgreSQL
`LISTEN/NOTIFY` as the primary job dispatch mechanism, because it is best-effort and would weaken the
durable outbox and claim model.

## ADR-020: Independent system status reporting for the operator console

**Status:** accepted and implemented.

**Context.** The overview screen originally polled `/actuator/health/readiness` and showed one
API-ready dot. That is the right contract for container health checks, but it cannot tell an operator
which dependency is unhealthy. In a split deployment an API-only container reports ready while
workers or RabbitMQ may be down.

**Decision.** Add `GET /api/system/status` for the dashboard. It returns `generatedAt`, `demoMode`,
and independently probed snapshots for the database (`SELECT 1` with a 2-second timeout), outbox
(unpublished count and oldest age), broker (enabled/up/down/disabled, ready queue depth, consumer
count, dead-letter depth), and the local worker runtime (enabled, mode, running, accepting work,
worker id). Probe failures degrade to `DOWN`, unavailable, or null fields instead of failing the
endpoint. `WorkerRuntime` implements `WorkerStatusProbe`; `RabbitBrokerStatusProbe` implements
`BrokerStatusProbe` only when messaging is enabled, keeping execution and messaging types out of the
observability package and controller. The readiness health group remains for container orchestration
and includes `readinessState` and `db`.

**Why.** Operators need to tell an API reachability problem apart from a database outage, outbox
backlog, broker outage, or missing consumers. In messaging mode the dashboard uses
`broker.consumers` to tell whether worker instances are connected, because an API-only process cannot
observe worker processes directly. Keeping this view separate from readiness preserves the simple
binary signal orchestrators expect while giving the console component-level detail.

**Trade-offs.** Polling runs short database queries and AMQP management queue checks; the dashboard
polls every 10 seconds per open tab while auto-refresh is on, so this is meant for the internal
console rather than high-frequency external monitoring. A short server-side cache and combined outbox
query (ADR-022) reduce repeated probes. Worker fields describe only the responding process. Like the
rest of the v1 console, the endpoint is unauthenticated and exposes deployment-level operational
metadata on the same trusted network.

**Rejected.** Overloading `/actuator/health/readiness` with detailed UI payloads, because readiness
is a health-check contract and should stay a stable binary signal. Separate endpoints per dependency,
because the System card needs one consistent snapshot and one request cadence. Relying only on
Prometheus, because the console needs a human-readable summary without a metrics stack. Reporting
local worker state only, because API-only deployments would always show workers disabled even while
separate workers are consuming.

## ADR-021: Opt-in demo mode seeds through the real service path

**Status:** accepted and implemented.

**Decision.** Demo mode is controlled by `retrybox.demo.enabled` (default `false`) and
`retrybox.demo.tenant` (default `demo`). Local Compose enables it for the demo tenant; the `prod`
profile keeps it off. `DemoDataSeeder` runs only when demo mode is enabled and submits nine scenarios
through `JobService` using deterministic idempotency keys and stable payloads, so restarts and
concurrent instances replay existing jobs instead of duplicating them. The scenarios cover every
visible job state: quick completed jobs, a long-running job, a retry-wait job that fails once, a dead
job, future-scheduled jobs, and a cancelled job. `DemoExecutionPolicy` honors optional top-level
`demo` payload hints (`durationMs`, `failFirstAttempts`, `permanentFailure`) only when demo mode is
enabled. It implements the generic `JobExecutionPolicy` hook and is registered as a bean only when
demo mode is enabled; `JobExecutor` applies registered policies before the handler, so production
handlers contain no demo-specific code. Startup validation requires the demo tenant to appear in
`retrybox.tenants.allowed` when demo mode is on and rejects demo mode when the `prod` profile is
active.

**Why.** Screenshots, local evaluation, and UI work need realistic jobs with real attempts, events,
leases, cancellations, and outbox records. Submitting through `JobService` exercises the same
transactional writes, outbox publication, RabbitMQ delivery, and worker execution as user traffic,
so the demo cannot drift from production behavior. Local Compose can start from an empty volume and
immediately show meaningful dashboard states.

**Trade-offs.** The demo policy executes before handler payload validation, so a malformed demo
payload can fail with the demo hint's error first. A startup guard rejects demo mode when the `prod`
profile is active, in addition to `application-prod.yml` turning it off. Scheduled scenarios can race
on first concurrent startup; deterministic idempotency keys and replay handling keep the result
idempotent. Demo jobs remain in the demo tenant until its data is removed (`docker compose down -v`).

**Rejected.** Inserting rows directly with SQL or migrations, because that would fake state without
attempts, events, or outbox notifications and could diverge from invariants. Shipping checked-in
database dumps, because they rot with schema migrations and skip the live execution path. Hardcoding
sample data in the dashboard, because the console should only display server state.

## ADR-022: Cache status snapshots and read the outbox summary in one query

**Status:** accepted and implemented.

**Context.** Every open dashboard tab polls `/api/system/status` every 10 seconds. Each poll
previously ran `SELECT 1`, two outbox aggregate queries (pending count and oldest timestamp), and
AMQP management queue inspection. Multiple tabs on one API instance repeated identical probes that
change slowly.

**Decision.** `SystemStatusService` caches the assembled snapshot for `retrybox.status.cache-ttl`
(default `3s`; zero disables caching, negative values are rejected at startup). The cache is per
API instance, lazy (the next caller after expiry refreshes it), and guarded so concurrent callers
wait for one probe pass instead of running duplicates. `OutboxRepository.pendingSnapshot()` replaces
the two status probes with a single aggregate query returning `count(*)` and `min(created_at)` for
unpublished rows. The existing separate methods remain for metrics and other callers.

**Why.** A three-second cache cuts repeated dashboard probes without making the card noticeably
stale, and one aggregate query halves the outbox read cost while keeping the API response shape
unchanged. Zero disables caching for tests or deployments that need live readings.

**Trade-offs.** Status can lag by up to the cache TTL, and a refresh still blocks waiting callers
while probes run. The snapshot is per instance, so split deployments can briefly report different
instances' local worker state. Cached status is not a monitoring or alerting signal; use Prometheus
metrics for that.

**Rejected.** Client-side deduplication only, because separate tabs and processes still hit the
server. A scheduled probe loop, because an unused API would keep probing. Raising the dashboard poll
interval, because it also delays the UI's own failure feedback.

## ADR-023: Bounded automated retention cleanup on worker instances

**Status:** accepted and implemented.

**Context.** `outbox_events` and `job_events` are append-only. Published outbox rows are no longer
needed for delivery correctness once `published_at` is set, and events of long-finished jobs are
only needed within the incident-investigation window. The original design left this as manual SQL,
which is easy to forget in a long-running deployment.

**Decision.** Worker instances run `RetentionScheduler` with configuration under
`retrybox.retention.*`: enabled by default, hourly sweep, 30-day windows for published outbox rows
and events of terminal jobs, and a cap of 10 batches of 1,000 rows per table per run. Each batch is
a single `DELETE ... USING` statement over a `FOR UPDATE SKIP LOCKED` CTE. Outbox cleanup requires
`published_at IS NOT NULL` and `published_at < cutoff`. Event cleanup joins `jobs` and requires the
job to be terminal (`COMPLETED`, `DEAD`, `CANCELLED`) with `completed_at < cutoff`, and the event's
own `occurred_at < cutoff`. A database error stops that table's sweep for the run and is logged; the
other table is still attempted. `V5` adds a partial index on published outbox timestamps. Jobs and
attempts are never deleted.

**Why.** A bounded, idempotent background sweep keeps append-only history from growing without
bound while preserving the delivery contract: unpublished outbox rows are durable intents, active
jobs keep their full event timeline, and recent terminal jobs remain inspectable in the UI. Running
it on workers keeps maintenance off API-only instances. `SKIP LOCKED` and batching avoid long locks
against job claiming and outbox publication, and concurrent workers are safe.

**Trade-offs.** Retention is eventual, not exact; a row can live up to the sweep interval beyond the
window. Failed or slow publications, and outbox rows created in polling mode where no publisher
runs, stay unpublished and are never removed by design; this surfaces as backlog rather than silent
loss. There is no archive before delete, and no per-tenant retention override.

**Rejected.** A database cron extension or external job, because it adds deployment dependencies
outside the application image. Deleting rows of active or recent terminal jobs, because the
dashboard's detail view relies on their events. Time-based partitioning, because the data volume
does not yet justify migration complexity.
