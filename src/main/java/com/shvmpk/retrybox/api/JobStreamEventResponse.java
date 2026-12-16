package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.JobChange;
import com.shvmpk.retrybox.job.domain.JobStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Event payload pushed over the job SSE stream. The tenant is intentionally omitted because the
 * stream is already scoped to the authenticated subscription request.
 */
public record JobStreamEventResponse(
        long eventId, UUID jobId, String eventType, JobStatus previousState, JobStatus newState, Instant occurredAt) {

    public static JobStreamEventResponse from(JobChange change) {
        return new JobStreamEventResponse(
                change.eventId(),
                change.jobId(),
                change.eventType(),
                change.previousState(),
                change.newState(),
                change.occurredAt());
    }
}
