# Design decisions

This document records the decisions that shape RetryBox and the alternatives that were rejected.
Each decision is written as an architecture decision record (ADR) so later changes can be judged
against the original reasoning.

## ADR-001: PostgreSQL is the queue and the system of record

**Status:** accepted for Stage 1.

**Context.** Stage 1 must deliver atomic claiming, leases, retries, recovery, and tenant-scoped
inspection without operating a second stateful system. The target production database is
PostgreSQL. SQLite cannot reproduce the row-locking and concurrency behavior that the reliability
guarantees depend on.

**Decision.** Jobs live in PostgreSQL. Claiming uses a single `UPDATE ... FROM (SELECT ... FOR UPDATE
SKIP LOCKED)` statement so concurrent workers never receive the same job. Job state, attempt history,
and lifecycle events are committed transactionally with the state transition.

**Consequences.**

- One datastore to back up, migrate, monitor, and secure.
- At-least-once handoff requires no cross-system transaction.
- Polling introduces latency; the default poll interval is 500 ms and is configurable.
- Stage 2 can introduce RabbitMQ as a wake-up signal without changing the source of truth.

**Rejected alternatives.**

- SQLite: no suitable row-level locking semantics and no production parity.
- In-memory queue: loses accepted work on restart.
- RabbitMQ as the primary store in Stage 1: adds a second consistency boundary before the core
  engine is proven.

## ADR-002: Modular monolith with explicit layer boundaries

**Status:** accepted.

**Decision.** The application remains a single deployable artifact organized into `api`, `job`,
`execution`, `retry`, `recovery`, `persistence`, `observability`, `platform`, and `config`
packages. ArchUnit rules enforce the important dependency directions: the job core does not depend
on adapters, the API does not reach into persistence or execution internals, and module slices must
be cycle-free.

**Consequences.**

- The domain and state machine can be tested without Spring or a database.
- Stage 2 can split API and worker roles at runtime with `retrybox.worker.enabled` before splitting
  them into separate services.
- Package boundaries are enforced continuously rather than by convention.

**Rejected alternatives.**

- Microservices in Stage 1: distributed transactions and operational overhead before there is a
  scaling requirement.
- A single flat package: makes the reliability-critical boundaries invisible.

## ADR-003: Spring JDBC with explicit SQL instead of JPA

**Status:** accepted.

**Decision.** Persistence uses `JdbcClient` and hand-written SQL. The claim, lease renewal,
completion, recovery, and manual-retry paths are all expressed as conditional updates with explicit
predicates. Row mapping is explicit.

**Consequences.**

- Locking clauses, `SKIP LOCKED`, `RETURNING`, and fencing predicates are visible in one place.
- No hidden flush timing, dirty checking, or lost-update behavior.
- Schema changes require deliberate SQL and migration work.

**Rejected alternatives.**

- JPA/Hibernate: the critical operations are set-based and predicate-guarded, not entity-lifecycle
  operations. Lazy loading and flush ordering add failure modes without benefit here.
- A queue library: hides the fencing and recovery semantics that this project exists to demonstrate.

## ADR-004: Lease-based ownership with fencing by claim generation

**Status:** accepted.

**Decision.** A claim increments `claim_generation` and sets `locked_by` plus `lease_expires_at`.
Every mutation of a running job must match the job id, `RUNNING` status, claim generation, and
worker id. Leases are renewed by a heartbeat. A worker that loses its lease is interrupted, and any
late completion is rejected by the predicate and recorded as a stale result. Recovery resets expired
`RUNNING` jobs using another generation increment.

**Consequences.**

- A paused process, network partition, or long database outage cannot commit a result after another
  worker has taken over.
- Progress cannot be recovered from the middle of a handler; the job is retried from the start.
- Wall-clock execution is capped by `retrybox.worker.max-execution-time`.

**Rejected alternatives.**

- Worker id alone as the fence: a restarted worker could reuse its id and commit stale work.
- Timestamp-only fencing: clock skew and equal timestamps make the predicate ambiguous.
- No fencing: recovery would create duplicate terminal writes and corrupt attempt history.

## ADR-005: Three active states plus terminal outcomes

**Status:** accepted.

**Decision.** The persistent job states are `PENDING`, `RUNNING`, `RETRY_WAIT`, `COMPLETED`, `DEAD`,
and `CANCELLED`. A failed attempt is an attempt outcome, not a job state. `DEAD` is terminal until an
operator explicitly retries it; the manual retry extends `max_attempts` and preserves prior attempts
and events. The allowed transitions are centralized in `JobStateMachine`.

**Consequences.**

- The state column answers "what is the scheduler allowed to do next" without extra interpretation.
- Attempt history remains a complete audit trail across manual retries.
- `completed_at` is set for every terminal state, including `DEAD` and `CANCELLED`.

## ADR-006: Cooperative cancellation

**Status:** accepted.

**Decision.** Cancelling a `PENDING` or `RETRY_WAIT` job is an immediate conditional transition to
`CANCELLED`. Cancelling a `RUNNING` job records `cancel_requested_at` and returns `202`; the next
heartbeat observes the flag and interrupts the handler. The execution thread still records the
outcome through the fenced completion path. Expired leases with a cancellation request are recovered
as `CANCELLED`, not retried.

**Consequences.**

- Cancellation never races with an in-flight completion in a way that produces a terminal state
  without an attempt record.
- A handler that ignores interrupts can run until the execution deadline; the state converges when
  the lease is recovered.
- Repeated cancel requests are idempotent while the job remains `RUNNING` with the flag set.

## ADR-007: Retry classification is conservative by default

**Status:** accepted.

**Decision.** `PermanentJobException` and invalid handler payloads are permanent failures.
`RetryableJobException` is explicitly transient. Any other exception is treated as transient, so
unknown infrastructure failures consume the retry budget instead of silently killing jobs. A missing
handler is a permanent failure. Exhausted attempts or permanent failures move the job to `DEAD`.

Backoff is exponential with a multiplier, a maximum delay, and symmetric jitter. The delay for
attempt `n` is `min(initialDelay * multiplier^(n-1), maxDelay)`, multiplied by a random factor in
`[1-jitter, 1+jitter]`.

**Consequences.**

- A programming bug that throws `IllegalArgumentException` is not retried pointlessly.
- A transient provider outage that throws an unclassified exception still gets retries.
- Handlers can override classification explicitly when needed.

## ADR-008: Idempotent submission uses canonical JSON and a request hash

**Status:** accepted.

**Decision.** `(tenant_id, idempotency_key)` is unique when the key is present. The idempotency hash
covers tenant, job type, canonical payload, schema version, priority, max attempts, and requested
schedule. JSON object keys are sorted recursively; array order is preserved. A repeated key with the
same hash returns the original job (`200`, `Idempotency-Replayed: true`); a repeated key with a
different hash returns `409`. A concurrent unique-key violation is resolved by re-reading the winner
and replaying or conflicting.

**Consequences.**

- Client retries are safe even when the first response was lost.
- Formatting differences that do not change JSON semantics do not create false conflicts.
- The payload is stored as canonical JSON in a `JSONB` column; PostgreSQL may reformat the text
  representation, so consumers must compare JSON semantically, not byte-for-byte.
- Payload schema versioning is part of the contract; only version 1 is accepted by this deployment.

## ADR-009: Worker threads are daemon threads

**Status:** accepted.

**Decision.** Scheduler and worker threads are daemon threads. Graceful shutdown stops claiming,
stops maintenance tasks, then drains handlers for `shutdown-grace`. Work that cannot finish is left
for lease recovery.

**Consequences.**

- An unresponsive handler cannot prevent JVM shutdown indefinitely.
- Shutdown can cause a retried attempt rather than a lost job; this is consistent with
  at-least-once delivery.

## ADR-010: Tenant identity is an API boundary, not authentication

**Status:** accepted for Stage 1.

**Decision.** Every job request requires `X-Tenant-Id`. All reads, writes, and uniqueness checks are
scoped by tenant. The tenant value is validated against a restricted character set and length.

**Consequences.**

- Cross-tenant access through the API is prevented by query predicates, not by client-side filtering.
- In a production deployment, an authenticating gateway must derive the tenant from a verified
  principal and overwrite the header; a client-supplied header alone is not an authorization
  mechanism.
- Per-tenant admission controls currently limit outstanding pending work and payload size.

## ADR-011: Observability is part of the execution path

**Status:** accepted.

**Decision.** Submission, completion, retries, dead-letter transitions, lease loss, stale results,
execution deadlines, and admission rejections are counted with Micrometer. Job state transitions
append to `job_events`; attempts append to `job_attempts`. Logs use structured key-value fields for
job id, worker id, attempt number, status, and duration. The `prod` profile emits ECS JSON.

**Consequences.**

- Incidents can be reconstructed from the event trail, not only from logs.
- Metrics are low-cardinality: job type and terminal status, never job id.
- The event and attempt tables grow with execution volume; retention is an operational concern for a
  later stage.

## ADR-012: Stage 2 evolves the same engine

**Status:** accepted, implemented.

**Decision.** Stage 2 adds RabbitMQ, a transactional outbox, and multiple independent worker
deployments to the existing engine. The database remains the source of truth; messaging provides
wake-up delivery. API-only instances run with `retrybox.worker.enabled=false`; worker instances
consume notifications and run recovery and retry promotion. The broker never owns job state.

**Consequences.**

- The Stage 1 correctness model (atomic claim, fencing, recovery) remains valid with multiple
  workers.
- No separate database migration milestone is needed; the outbox schema is an additive Flyway
  migration.
- The broker is operationally necessary for low-latency dispatch, but losing it delays work rather
  than dropping it. Unpublished rows remain in the outbox and workers can still drain the database.

## ADR-013: Transactional outbox for reliable publication

**Status:** accepted.

**Context.** Updating a job to `PENDING` and publishing a RabbitMQ notification are two systems. A
dual write would either lose notifications (database commit, broker publish fails) or publish
notifications for rolled-back transitions. The engine also allows multiple API and worker instances,
so publication must be coordinated without a single scheduler.

**Decision.** Every transition that makes a job claimable inserts an `outbox_events` row in the same
database transaction as the job update: submission, retry promotion, manual retry, claim release,
and lease recovery back to `PENDING`. `OutboxPublisher` claims due rows with `FOR UPDATE SKIP
LOCKED` and a publisher lease, publishes outside the transaction, waits for broker settlement, and
only then marks the row published. Failures back off exponentially and defer the rest of the claimed
batch. Every role runs the publisher.

**Consequences.**

- A committed job always has a durable notification intent, and a rolled-back job never emits one.
- A crash after broker acceptance but before `markPublished` republishes the row; duplicate
  notifications are expected and harmless because consumption claims the job idempotently.
- The outbox table grows with accepted work; retention is a later operational concern.
- Publication is at-least-once, never exactly-once.

**Rejected alternatives.**

- Publish inside the job transaction: the broker is not transactional with PostgreSQL, so a rollback
  could still emit a notification and a crash could lose one.
- Poll PostgreSQL for due jobs only: correct but adds up to a poll interval of latency and keeps every
  worker scanning the table.
- Change data capture: operationally heavier than the required Stage 2 scope.

## ADR-014: RabbitMQ topology and AMQP 1.0 client

**Status:** accepted.

**Decision.** The transport is RabbitMQ 4.4 with Boot 4's AMQP 1.0 starter
(`spring-boot-starter-amqp-rabbitmq`). Messaging uses a durable direct exchange and a durable quorum
ready queue. Messages are persistent and published with settlement confirmation. Consumers use manual
settlement, bounded initial credits, one consumer slot per worker thread, and a quorum delivery limit
as a broker-side backstop. Rejected messages route through a durable dead-letter exchange to a
separate durable quorum dead-letter queue.

**Consequences.**

- Quorum queues provide durable, replicated delivery and broker-side delayed retry.
- The dead-letter queue is isolated from application-level `DEAD` jobs, which remain in PostgreSQL.
- Publisher confirms make broker acceptance the boundary before the outbox row is cleared.
- The topology is intentionally small: one exchange and one ready queue in Stage 2.

**Rejected alternatives.**

- Classic queues: no quorum delivery limit or quorum delayed retry semantics.
- A separate retry queue with a TTL and dead-letter loop: adds topology and a second place to inspect
  retry state; broker delayed retry is sufficient for transport failures.
- Auto-acknowledgment: would drop notifications on a consumer crash.
- The Stage 1 `spring.rabbitmq.*` client path: Boot 4.2's AMQP starter uses AMQP 1.0 and the
  `spring.amqp.rabbitmq.*` properties.

## ADR-015: Idempotent consumption and split retry domains

**Status:** accepted.

**Decision.** A consumer parses the notification, checks the worker lifecycle state, and calls
`claimById` for exactly the referenced job. Claiming still uses the atomic, fenced database update,
so a duplicate notification cannot start a second attempt. Unclaimable notifications for completed
jobs are acknowledged; notifications for jobs that are not due yet are re-emitted through the outbox
at the job's execution time; unknown or malformed notifications are discarded to the dead-letter
queue.

Transport failures use `Consumer.Context.delayedRetry` with a bounded delivery budget and then
discard to the dead-letter queue. Business failures are persisted as attempt outcomes and the next
job state in PostgreSQL, then acknowledged. The database-backed retry scheduler remains the only
application-level retry scheduler.

**Consequences.**

- Duplicate delivery is normal and does not duplicate execution.
- A database outage does not create an unbounded redelivery loop.
- Broker retries and job retries are separate concerns: the broker retries delivery, the database
  retries execution.
- Handlers still need idempotent side effects because a worker can crash after committing a result
  but before acknowledging the notification.

**Rejected alternatives.**

- Exactly-once consumption: impossible across PostgreSQL and RabbitMQ without distributed
  transactions or a deduplication store.
- Requeue immediately on every failure: hot loops during an outage.
- Retry business failures through the broker: splits the retry policy across two systems and hides
  attempts from `job_attempts`.

## ADR-016: Runtime role split without service extraction

**Status:** accepted.

**Decision.** API and worker responsibilities are separated by configuration in the same artifact.
`retrybox.worker.enabled=false` starts an API-only instance: HTTP endpoints and the outbox publisher,
but no execution, recovery, or retry promotion. A worker instance runs with the worker runtime
enabled and can disable its web server. Listener containers start only for worker instances, and
listener shutdown is ordered before worker runtime shutdown so in-flight handlers can settle before
the database pool closes.

**Consequences.**

- Multiple workers can run against one database and one broker with independent concurrency.
- Scaling is a deployment concern, not a code change.
- The artifact keeps one build, one migration history, and one configuration model.
- Extracting physical services remains possible later once independent scaling or failure isolation
  is actually required.

## ADR-017: FIFO delivery in messaging mode instead of strict priority ordering

**Status:** accepted.

**Decision.** The messaging topology uses one FIFO ready queue per deployment. Job priority remains
in PostgreSQL and still controls claim order in database-polling mode, but it does not reorder
RabbitMQ notifications. Workers claim only the notified job id, so dispatch order is broker
delivery order; concurrent consumers further relax execution ordering.

**Consequences.**

- Delivery order is predictable and fair: sustained high-priority traffic cannot starve lower
  priorities, and there are no empty priority queues or reserved consumers to operate.
- Deployments that need strict ordering must disable messaging and use the database-polling worker,
  where the claim query orders by priority, due time, and creation time.
- Priority remains a durable job attribute and is available to future scheduling strategies.

**Rejected alternatives.**

- One queue and consumer set per priority band: multiplies topology, reserves idle capacity, and
  still needs an aging rule to prevent starvation.
- A scheduler that delays low-priority notifications: adds a second scheduling authority beside the
  PostgreSQL retry scheduler and complicates recovery.
- Priority-ordered consumer selection: RabbitMQ delivers from a queue in FIFO order; client-side
  reordering would buffer acknowledged work and weaken backpressure.
