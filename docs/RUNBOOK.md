# Runbook

Signals, metrics, and the local Prometheus/Grafana stack are described in
[`OBSERVABILITY.md`](OBSERVABILITY.md). Use these checks from the repository root on the local
Compose stack. On the single-host AWS deployment, run the SQL and service checks on the instance
(for example through SSM Run Command or an SSM session) and reach Prometheus, Grafana, and RabbitMQ
through the port-forwarding commands in [`deploy/README.md`](../deploy/README.md).

Start with the read-only overview:

```bash
curl -fsS http://localhost:8080/api/system/status
docker compose ps
docker compose logs --tail=100 api worker
```

Grafana is at `http://localhost:3001`, Prometheus alerts are at `http://localhost:9090/alerts`, and
the dashboard console is at `http://localhost:3000`.

## Stuck jobs

A job is stuck when it stays `RUNNING` past its lease, stays `PENDING` without a due notification,
or never finishes.

1. **Find jobs holding leases or waiting to run:**

   ```bash
   docker compose exec -T postgres psql -U retrybox -d retrybox -c "
   SELECT id, tenant_id, job_type, status, attempt_count, locked_by,
          lease_expires_at, now() AS db_now
   FROM jobs
   WHERE status IN ('RUNNING', 'RETRY_WAIT')
   ORDER BY lease_expires_at NULLS LAST, created_at;"
   ```

   A `RUNNING` job whose `lease_expires_at` is in the past should be recovered by
   `RecoveryScheduler` automatically. The worker lease defaults to 30 seconds, heartbeats run every
   10 seconds, and the recovery sweep runs every 10 seconds. A hard-killed worker stops renewing its
   lease; a surviving worker records the old attempt as `ABANDONED`, emits `LEASE_EXPIRED`, returns
   the job to `PENDING`, and claims it again.

2. **Inspect the job, attempts, and event timeline:**

   ```bash
   JOB_ID=<job-id>
   curl -fsS -H 'X-Tenant-Id: demo' "http://localhost:8080/api/jobs/$JOB_ID"
   curl -fsS -H 'X-Tenant-Id: demo' "http://localhost:8080/api/jobs/$JOB_ID/attempts"
   curl -fsS -H 'X-Tenant-Id: demo' "http://localhost:8080/api/jobs/$JOB_ID/events"
   ```

3. **Check workers and database access.** If no recovery happens, confirm workers are running and
   connected to the database and broker (`docker compose ps`, `docker compose logs --tail=100
   worker`, and the `broker` / `worker` sections of `/api/system/status`). Start or restart a lost
   worker; if the only worker is down, scale one back up before waiting for lease recovery:
   `docker compose up -d --scale worker=2`.

4. **Cancel or retry deliberately.**
   - `POST /api/jobs/{id}/cancel` requests cancellation; a running handler is interrupted
     cooperatively.
   - A job in `DEAD` has exhausted retries or failed permanently. Inspect its attempts and
     `lastError`, fix the cause, then `POST /api/jobs/{id}/retry`. The retry endpoint only accepts
     `DEAD` jobs.
   - Avoid editing `jobs`, `job_attempts`, or `outbox_events` by hand. Lease ownership, claim
     generations, and outbox rows are what keep recovery safe.

5. **If the broker was lost without its volume,** queued notifications may be gone even though jobs
   remain durable in PostgreSQL. Follow the broker-restart procedure in
   [`DESIGN.md`](DESIGN.md#203-broker-restart) (use database polling or republish safe `job.ready`
   notifications; do not delete outbox rows).

A recorded local drill of this recovery path is in
[`INCIDENT_REPORT.md`](INCIDENT_REPORT.md).

## Queue backlogs

A backlog shows up as growing ready-queue depth, pending outbox rows, or oldest pending job age in
Grafana, or as slow job progress in `/api/system/status`.

1. **Identify which stage is backed up:**

   ```bash
   curl -fsS http://localhost:8080/api/system/status
   docker compose exec -T postgres psql -U retrybox -d retrybox -c "
   SELECT status, count(*) FROM jobs GROUP BY status ORDER BY status;"
   docker compose exec -T postgres psql -U retrybox -d retrybox -c "
   SELECT id, status, priority, next_execution_at, attempts, left(coalesce(last_error, ''), 120) AS last_error
   FROM outbox_events
   WHERE published_at IS NULL
   ORDER BY available_at
   LIMIT 20;"
   ```

   - **Ready-queue depth growing with consumers healthy:** handlers are slower than arrival or the
     queue has more work than worker lanes can consume. Add workers with
     `docker compose up -d --scale worker=2` (local) or raise `worker_replicas` in the Terraform
     deployment. Each worker contributes `RETRYBOX_WORKER_CONCURRENCY` consumer lanes (4 by
     default).
   - **Ready-queue depth growing with `broker.consumers` at 0 or falling:** workers are down,
     disconnected from RabbitMQ, or cannot reach PostgreSQL. Restart or scale workers and check
     `docker compose logs --tail=100 worker` plus RabbitMQ connectivity.
   - **`retrybox_outbox_pending` growing and ready-queue depth low:** the publisher cannot reach
     RabbitMQ or another process is not publishing. Check RabbitMQ health and API/worker logs.
     Committed outbox rows are retried with backoff and are never lost; do not purge them. Scheduled
     future jobs normally keep one unpublished outbox row until `available_at`, so a small
     non-zero outbox count with a future `available_at` is expected.
   - **Oldest pending age growing while ready queue and outbox look normal:** check whether the
     oldest `PENDING`/`RETRY_WAIT` jobs are simply scheduled for the future (`next_execution_at`),
     or whether workers are down. Compare `next_execution_at` with `now()`.

2. **Broker restarts are safe.** Workers and publishers reconnect automatically. Watch
   `retrybox_outbox_pending` fall and ready-queue depth move after the broker returns. For a broker
   recreated without its volume, follow the recovery steps in
   [`DESIGN.md`](DESIGN.md#203-broker-restart).

3. **Do not “fix” a backlog by deleting outbox rows or purging the ready queue.** Accepted jobs are
   durable in PostgreSQL; duplicate notifications are harmless and lease recovery / retry promotion
   can republish work.

## Dead-letter queue growing

The `RetryBoxDeadLetterQueueGrowing` alert fires after `retrybox.jobs.dead` has held one or more
messages for 1 minute. A dead-letter message is a broker notification that could not be processed;
it is **not** the same as an application job in `DEAD`. Keep the two separate.

1. **Inspect the messages without consuming them.** Open the RabbitMQ management UI at
   `http://localhost:15672` (`retrybox` / `retrybox` locally), open Queues → `retrybox.jobs.dead`,
   and use **Get messages** with requeue. From the CLI:

   ```bash
   curl -fsS -u retrybox:retrybox 'http://localhost:15672/api/queues/%2F/retrybox.jobs.dead' \
     | python3 -m json.tool | grep -E '"messages"|"messages_ready"|"consumers"'

   curl -fsS -u retrybox:retrybox \
     'http://localhost:15672/api/queues/%2F/retrybox.jobs.dead/get' \
     -H 'Content-Type: application/json' \
     -d '{"count":10,"ackmode":"ack_requeue_true","encoding":"auto","truncate":50000}'
   ```

2. **Find the cause.** Valid notifications are JSON objects of the form
   `{"jobId":"<job-id>"}`. A malformed body means a publisher bug or a manual/bad injection; an
   unknown job id means a stale publisher or manual replay; repeated consumer failures point to
   infrastructure problems. Check the matching job row and worker/API logs:

   ```bash
   curl -fsS -H 'X-Tenant-Id: demo' "http://localhost:8080/api/jobs/<job-id>"
   docker compose exec -T postgres psql -U retrybox -d retrybox -c \
     "SELECT id, status, attempt_count, last_error FROM jobs WHERE id = '<job-id>';"
   ```

3. **Recover existing work by republishing safely.** For a real job whose notification was lost or
   dead-lettered, republish a `job.ready` message; duplicate notifications are safe because claiming
   is atomic:

   ```bash
   curl -fsS -u retrybox:retrybox -X POST \
     'http://localhost:15672/api/exchanges/%2F/retrybox.jobs/publish' \
     -H 'Content-Type: application/json' \
     -d '{"properties":{},"routing_key":"job.ready","payload":"{\"jobId\":\"<job-id>\"}","payload_encoding":"string"}'
   ```

   A `RUNNING` or `RETRY_WAIT` job can also be recovered by lease recovery or retry promotion,
   which creates a new outbox event. For a job in application-level `DEAD`, use
   `POST /api/jobs/{id}/retry` instead.

4. **Purge only investigated messages.** Fix the producer/consumer problem first, then purge the
   dead-letter queue if the messages are confirmed unneeded:

   ```bash
   curl -fsS -u retrybox:retrybox -X DELETE \
     'http://localhost:15672/api/queues/%2F/retrybox.jobs.dead/contents'
   ```

   Confirm the alert clears at `http://localhost:9090/alerts` and the dead-letter queue depth in
   Grafana returns to zero. Do not purge the queue as a substitute for checking job state.
   Background is in [`DESIGN.md`](DESIGN.md#205-dead-letter-queue).
