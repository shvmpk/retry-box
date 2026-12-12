CREATE TABLE jobs (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    job_type VARCHAR(64) NOT NULL,
    payload JSONB NOT NULL,
    payload_schema_version INTEGER NOT NULL DEFAULT 1,
    payload_hash VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    priority INTEGER NOT NULL DEFAULT 100,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL DEFAULT 5,
    next_execution_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    locked_by VARCHAR(128),
    lease_expires_at TIMESTAMPTZ,
    claim_generation BIGINT NOT NULL DEFAULT 0,
    idempotency_key VARCHAR(128),
    cancel_requested_at TIMESTAMPTZ,
    last_error TEXT,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_jobs_status CHECK (status IN ('PENDING', 'RUNNING', 'RETRY_WAIT', 'COMPLETED', 'DEAD', 'CANCELLED')),
    CONSTRAINT ck_jobs_priority CHECK (priority BETWEEN 0 AND 1000),
    CONSTRAINT ck_jobs_attempts CHECK (attempt_count >= 0 AND max_attempts > 0),
    CONSTRAINT ck_jobs_payload_size CHECK (pg_column_size(payload) <= 65536)
);

CREATE UNIQUE INDEX ux_jobs_tenant_idempotency
    ON jobs (tenant_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE INDEX ix_jobs_claim
    ON jobs (status, priority, next_execution_at, created_at);

CREATE INDEX ix_jobs_lease
    ON jobs (status, lease_expires_at);

CREATE INDEX ix_jobs_tenant_created
    ON jobs (tenant_id, created_at DESC);

CREATE TABLE job_attempts (
    id UUID PRIMARY KEY,
    job_id UUID NOT NULL REFERENCES jobs (id) ON DELETE RESTRICT,
    attempt_number INTEGER NOT NULL,
    worker_id VARCHAR(128) NOT NULL,
    claim_generation BIGINT NOT NULL,
    started_at TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    outcome VARCHAR(32),
    error_type VARCHAR(255),
    error_message TEXT,
    duration_ms BIGINT,
    CONSTRAINT ux_job_attempt_number UNIQUE (job_id, attempt_number),
    CONSTRAINT ck_job_attempt_outcome CHECK (outcome IS NULL OR outcome IN ('SUCCEEDED', 'FAILED', 'ABANDONED', 'STALE', 'CANCELLED'))
);

CREATE INDEX ix_job_attempts_job
    ON job_attempts (job_id, attempt_number);

CREATE TABLE job_events (
    id BIGSERIAL PRIMARY KEY,
    job_id UUID NOT NULL REFERENCES jobs (id) ON DELETE RESTRICT,
    event_type VARCHAR(64) NOT NULL,
    previous_state VARCHAR(32),
    new_state VARCHAR(32),
    occurred_at TIMESTAMPTZ NOT NULL,
    metadata JSONB
);

CREATE INDEX ix_job_events_job
    ON job_events (job_id, occurred_at);
