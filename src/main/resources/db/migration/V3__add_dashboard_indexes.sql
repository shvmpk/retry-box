CREATE INDEX ix_jobs_tenant_status_next
    ON jobs (tenant_id, status, next_execution_at);

CREATE INDEX ix_job_events_occurred_at
    ON job_events (occurred_at);

CREATE INDEX ix_job_attempts_finished_at
    ON job_attempts (finished_at)
    WHERE duration_ms IS NOT NULL;
