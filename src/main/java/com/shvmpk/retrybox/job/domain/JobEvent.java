package com.shvmpk.retrybox.job.domain;

import java.time.Instant;
import java.util.UUID;

public record JobEvent(
        Long id,
        UUID jobId,
        String eventType,
        JobStatus previousState,
        JobStatus newState,
        Instant occurredAt,
        String metadata) {}
