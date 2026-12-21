# Incident report: worker killed mid-job (local failure drill)

This drill exercises the worker-loss recovery path described in
[`DESIGN.md`](DESIGN.md#204-worker-loss); see [`RUNBOOK.md`](RUNBOOK.md#stuck-jobs) for recovery
procedures.

- **Date:** 2026-12-20
- **Environment:** local Compose stack (`retrybox:local`), demo mode enabled, two worker containers
- **Scope:** controlled failure drill; no production or AWS deployment was involved
- **Drill command:** `DRILL_DURATION_MS=60000 ./scripts/drill-worker-kill.sh` (the script scales
  workers to 2 and kills the worker that claimed the job)

## What happened

The drill submitted a `FILE_PROCESSING` job for tenant `demo` with a 60-second demo duration:

- Job id: `deb2b35d-42cf-4a18-b7e5-472288e3d82a`
- Idempotency key: `drill-worker-kill-20261220T180158Z`
- Payload: `{"fileId":"drill-worker-kill.wav","operation":"TRANSCRIBE","demo":{"durationMs":60000}}`
- Submitted at `2026-12-20T18:01:58.412984Z`; attempt 1 started at `18:01:58.531958Z` on
  `retrybox-worker-1` (worker id `97bdfc826620:1:b6acece3`).
- At `18:01:59Z`, while the job was `RUNNING`, the drill disabled the container restart policy and
  sent `SIGKILL` to `retrybox-worker-1`.

## How it was detected

The drill polls the job API every 0.5 seconds (job, attempts, and events). At `18:01:59Z`,
immediately after the kill, it observed the job still `RUNNING` with attempt 1 unfinished and events
`SUBMITTED`, `CLAIMED`. There is deliberately no alert dedicated to a single worker kill; the
configured `RetryBoxDeadLetterQueueGrowing` alert covers only broker dead letters and stayed
inactive because the notification was recovered, not dead-lettered. The lease/attempt timeline is
the evidence used to detect and confirm the failure.

## How it recovered

- **Lease expiry:** after the default 30-second lease expired, `LEASE_EXPIRED` was recorded at
  `2026-12-20T18:02:29.389053Z` (30 seconds after the kill). Attempt 1 was marked `ABANDONED` for
  `97bdfc826620:1:b6acece3`, and the job returned to `PENDING`.
- **Recovery on the surviving worker:** `retrybox-worker-2` (worker id
  `ba4c9ca0cf32:1:07f063fe`) claimed the job at `18:02:29.708152Z` as attempt 2 and completed it at
  `18:03:32.114100Z` (`durationMs` 62403). The job ended `COMPLETED` with `attemptCount` 2 and the
  event sequence `SUBMITTED → CLAIMED → LEASE_EXPIRED → CLAIMED → COMPLETED`.
- **No replay after restart:** `retrybox-worker-1` was restarted at `18:03:32Z`. After restart the
  job remained `COMPLETED` with exactly 2 attempts. A follow-up `EMAIL_NOTIFICATION` job
  (`97cb297c-21b1-4cd1-bef7-f26772a52ed6`) completed at `18:03:38Z`, confirming the restarted worker
  rejoined the pool.
- **Semantics:** recovery is at-least-once. The recovered attempt executed the handler again, so a
  real side-effecting handler must be idempotent using the job id. The killed worker never produced
  a late result; if it had returned after recovery, `claim_generation` fencing would reject it as
  stale.
