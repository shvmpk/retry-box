#!/usr/bin/env bash
#
# Failure drill: kill the worker that owns a running job with SIGKILL, leave it down, and
# observe lease expiry, recovery, and completion on a surviving worker. Then restart the
# killed worker and prove it does not replay the completed job.
#
# Runs against the local Compose stack (demo mode must be enabled for the long-running
# demo job payload). Override BASE_URL, TENANT, DRILL_DURATION_MS, or COMPOSE_FILE as needed.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

COMPOSE_FILE="${COMPOSE_FILE:-compose.yaml}"
BASE_URL="${BASE_URL:-http://localhost:8080}"
TENANT="${TENANT:-demo}"
DURATION_MS="${DRILL_DURATION_MS:-90000}"
WORKER_REPLICAS="${WORKER_REPLICAS:-2}"

compose=(docker compose -f "$COMPOSE_FILE")

log() {
    printf '[%s] %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*"
}

json_field() {
    # json_field <json> <python expression using d>
    python3 -c 'import json,sys; d=json.loads(sys.argv[1]); print(eval(sys.argv[2]))' "$1" "$2"
}

fetch_job() {
    curl -fsS "$BASE_URL/api/jobs/$JOB_ID" -H "X-Tenant-Id: $TENANT"
}

fetch_attempts() {
    curl -fsS "$BASE_URL/api/jobs/$JOB_ID/attempts" -H "X-Tenant-Id: $TENANT"
}

fetch_events() {
    curl -fsS "$BASE_URL/api/jobs/$JOB_ID/events" -H "X-Tenant-Id: $TENANT"
}

log "Checking API readiness at $BASE_URL"
curl -fsS "$BASE_URL/actuator/health/readiness" >/dev/null

log "Ensuring $WORKER_REPLICAS worker containers are running"
"${compose[@]}" up -d --no-build --scale "worker=$WORKER_REPLICAS"
for _ in $(seq 1 40); do
    running_workers=$("${compose[@]}" ps -q worker | wc -l | tr -d ' ')
    if [[ "$running_workers" -ge "$WORKER_REPLICAS" ]]; then
        break
    fi
    sleep 1
done
running_workers=$("${compose[@]}" ps -q worker | wc -l | tr -d ' ')
if [[ "$running_workers" -lt "$WORKER_REPLICAS" ]]; then
    echo "ERROR: expected at least $WORKER_REPLICAS running workers, found $running_workers" >&2
    exit 1
fi
log "Running workers: $running_workers"

DRILL_KEY="drill-worker-kill-$(date -u +%Y%m%dT%H%M%SZ)"
PAYLOAD=$(python3 - "$DURATION_MS" <<'PY'
import json, sys
print(json.dumps({
    "fileId": "drill-worker-kill.wav",
    "operation": "TRANSCRIBE",
    "demo": {"durationMs": int(sys.argv[1])},
}))
PY
)
SUBMITTED=$(curl -fsS -X POST "$BASE_URL/api/jobs" \
    -H 'Content-Type: application/json' \
    -H "X-Tenant-Id: $TENANT" \
    -H "Idempotency-Key: $DRILL_KEY" \
    -d "{\"type\":\"FILE_PROCESSING\",\"payload\":$PAYLOAD}")
JOB_ID=$(json_field "$SUBMITTED" 'd["id"]')
if [[ ! "$JOB_ID" =~ ^[0-9a-fA-F-]{36}$ ]]; then
    echo "ERROR: unexpected job id '$JOB_ID'" >&2
    exit 1
fi
log "Submitted FILE_PROCESSING job $JOB_ID (requested duration ${DURATION_MS}ms, idempotency key $DRILL_KEY)"

# Wait for the job to start running and read the owning worker id from PostgreSQL. The
# worker id is "<hostname>:<pid>:<random>"; inside Compose the hostname is the container id.
OWNER_ID=""
LOCKED_BY=""
for _ in $(seq 1 60); do
    JOB=$(fetch_job)
    STATUS=$(json_field "$JOB" 'd["status"]')
    if [[ "$STATUS" == "COMPLETED" || "$STATUS" == "DEAD" || "$STATUS" == "CANCELLED" ]]; then
        echo "ERROR: job reached $STATUS before it could be killed. Is RETRYBOX_DEMO_ENABLED=true in $COMPOSE_FILE?" >&2
        exit 1
    fi
    if [[ "$STATUS" == "RUNNING" ]]; then
        LOCKED_BY=$("${compose[@]}" exec -T postgres psql -U retrybox -d retrybox -Atc \
            "SELECT coalesce(locked_by, '') FROM jobs WHERE id = '$JOB_ID'")
        if [[ -n "$LOCKED_BY" ]]; then
            break
        fi
    fi
    sleep 0.5
done
if [[ -z "$LOCKED_BY" ]]; then
    echo "ERROR: job $JOB_ID did not reach RUNNING with a lease owner" >&2
    exit 1
fi

for CID in $("${compose[@]}" ps -q worker); do
    HOSTNAME=$(docker inspect --format '{{.Config.Hostname}}' "$CID")
    if [[ "$LOCKED_BY" == "$HOSTNAME:"* ]]; then
        OWNER_ID="$CID"
        break
    fi
done
if [[ -z "$OWNER_ID" ]]; then
    echo "ERROR: could not map lease owner $LOCKED_BY to a running worker container" >&2
    exit 1
fi
OWNER_NAME=$(docker inspect --format '{{.Name}}' "$OWNER_ID" | sed 's#^/##')

log "Job $JOB_ID is RUNNING on $OWNER_NAME (workerId=$LOCKED_BY)"

log "Disabling restart for $OWNER_NAME and sending SIGKILL"
docker update --restart=no "$OWNER_ID" >/dev/null
docker kill --signal=SIGKILL "$OWNER_ID" >/dev/null
KILL_TIME=$(date -u +%Y-%m-%dT%H:%M:%SZ)
KILL_EPOCH=$(date +%s)
log "KILLED $OWNER_NAME with SIGKILL at $KILL_TIME"

DEADLINE_EPOCH=$((KILL_EPOCH + DURATION_MS / 1000 + 180))
LAST_SIGNATURE=""
LAST_STATUS=""
while (( $(date +%s) < DEADLINE_EPOCH )); do
    JOB=$(fetch_job)
    STATUS=$(json_field "$JOB" 'd["status"]')
    ATTEMPTS=$(fetch_attempts)
    ATTEMPT_SIG=$(json_field "$ATTEMPTS" '"|".join(str(a.get("outcome")) for a in d)')
    EVENTS=$(fetch_events)
    EVENT_SIG=$(json_field "$EVENTS" '"|".join(e.get("eventType","") for e in d)')
    SIGNATURE="$STATUS::$ATTEMPT_SIG::$EVENT_SIG"
    if [[ "$SIGNATURE" != "$LAST_SIGNATURE" ]]; then
        log "status=$STATUS attempts=[$ATTEMPT_SIG] events=[$EVENT_SIG] (+$(( $(date +%s) - KILL_EPOCH ))s since kill)"
        LAST_SIGNATURE="$SIGNATURE"
        LAST_STATUS="$STATUS"
    fi
    if [[ "$STATUS" == "COMPLETED" ]]; then
        break
    fi
    if [[ "$STATUS" == "DEAD" || "$STATUS" == "CANCELLED" ]]; then
        echo "ERROR: job ended in $STATUS instead of COMPLETED" >&2
        exit 1
    fi
    sleep 0.5
done

if [[ "$LAST_STATUS" != "COMPLETED" ]]; then
    echo "ERROR: timed out waiting for job $JOB_ID to complete (last status $LAST_STATUS)" >&2
    exit 1
fi

FINAL_ATTEMPTS=$(fetch_attempts)
FINAL_EVENTS=$(fetch_events)
python3 - "$JOB_ID" "$LOCKED_BY" "$FINAL_ATTEMPTS" "$FINAL_EVENTS" <<'PY'
import json, sys
job_id, locked_by, attempts_raw, events_raw = sys.argv[1:5]
attempts = json.loads(attempts_raw)
events = json.loads(events_raw)
outcomes = [a.get("outcome") for a in attempts]
workers = [a.get("workerId") for a in attempts]
event_types = [e.get("eventType") for e in events]
print(json.dumps({
    "jobId": job_id,
    "killedWorkerId": locked_by,
    "attempts": [
        {"attemptNumber": a.get("attemptNumber"), "workerId": a.get("workerId"), "outcome": a.get("outcome"),
         "startedAt": a.get("startedAt"), "finishedAt": a.get("finishedAt"), "durationMs": a.get("durationMs")}
        for a in attempts
    ],
    "events": [{"eventType": e.get("eventType"), "occurredAt": e.get("occurredAt")} for e in events],
}, indent=2))
assert outcomes == ["ABANDONED", "SUCCEEDED"], f"unexpected attempt outcomes: {outcomes}"
assert len(set(workers)) == 2, f"expected two distinct worker ids, got {workers}"
assert "LEASE_EXPIRED" in event_types, f"missing LEASE_EXPIRED event in {event_types}"
PY

# Bring the killed worker back and confirm the completed job is not replayed.
log "Restarting $OWNER_NAME and confirming the completed job is not replayed"
docker update --restart=unless-stopped "$OWNER_ID" >/dev/null
docker start "$OWNER_ID" >/dev/null
sleep 5

JOB=$(fetch_job)
FINAL_STATUS=$(json_field "$JOB" 'd["status"]')
RESTART_ATTEMPTS=$(fetch_attempts)
RESTART_COUNT=$(json_field "$RESTART_ATTEMPTS" 'len(d)')
if [[ "$FINAL_STATUS" != "COMPLETED" || "$RESTART_COUNT" -ne 2 ]]; then
    echo "ERROR: job changed after worker restart: status=$FINAL_STATUS attempts=$RESTART_COUNT" >&2
    exit 1
fi
log "After $OWNER_NAME restarted: status=$FINAL_STATUS, attempts=$RESTART_COUNT (no replay)"

# Submit a small follow-up job to prove the restarted worker rejoined the pool.
FOLLOW_UP=$(curl -fsS -X POST "$BASE_URL/api/jobs" \
    -H 'Content-Type: application/json' \
    -H "X-Tenant-Id: $TENANT" \
    -H "Idempotency-Key: $DRILL_KEY-follow-up" \
    -d '{"type":"EMAIL_NOTIFICATION","payload":{"recipient":"drill@example.com","subject":"Drill follow-up"}}')
FOLLOW_UP_ID=$(json_field "$FOLLOW_UP" 'd["id"]')
FOLLOW_UP_STATUS=""
for _ in $(seq 1 40); do
    FOLLOW_UP_JOB=$(curl -fsS "$BASE_URL/api/jobs/$FOLLOW_UP_ID" -H "X-Tenant-Id: $TENANT")
    FOLLOW_UP_STATUS=$(json_field "$FOLLOW_UP_JOB" 'd["status"]')
    if [[ "$FOLLOW_UP_STATUS" == "COMPLETED" ]]; then
        break
    fi
    sleep 0.5
done
if [[ "$FOLLOW_UP_STATUS" != "COMPLETED" ]]; then
    echo "ERROR: follow-up job $FOLLOW_UP_ID did not complete (status $FOLLOW_UP_STATUS)" >&2
    exit 1
fi
log "Follow-up job $FOLLOW_UP_ID completed after the killed worker rejoined"

log "DRILL PASSED: job $JOB_ID recovered on a surviving worker after SIGKILL at $KILL_TIME"
