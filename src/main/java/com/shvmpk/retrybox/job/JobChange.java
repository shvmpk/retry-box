package com.shvmpk.retrybox.job;

import com.shvmpk.retrybox.job.domain.JobStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * A lifecycle change published for a single job. Notifications are an optimization for the
 * operator console: delivery is at-most-once, so consumers must reconcile with the authoritative
 * job endpoints after a reconnect or gap.
 */
public record JobChange(
        long eventId,
        String tenantId,
        UUID jobId,
        String eventType,
        JobStatus previousState,
        JobStatus newState,
        Instant occurredAt) {}
