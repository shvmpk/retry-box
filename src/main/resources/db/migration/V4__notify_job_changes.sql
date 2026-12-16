CREATE OR REPLACE FUNCTION notify_job_change()
RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
    job_tenant_id VARCHAR(64);
BEGIN
    SELECT tenant_id INTO job_tenant_id
    FROM jobs
    WHERE id = NEW.job_id;

    PERFORM pg_notify(
        'retrybox_job_events',
        json_build_object(
            'eventId', NEW.id,
            'tenantId', job_tenant_id,
            'jobId', NEW.job_id,
            'eventType', NEW.event_type,
            'previousState', NEW.previous_state,
            'newState', NEW.new_state,
            'occurredAt', NEW.occurred_at
        )::text
    );

    RETURN NEW;
END;
$$;

CREATE TRIGGER job_events_notify
AFTER INSERT ON job_events
FOR EACH ROW
EXECUTE FUNCTION notify_job_change();
