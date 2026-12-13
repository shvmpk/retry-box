package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.platform.JsonCodec;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record JobResponse(
        UUID id,
        String tenantId,
        JobType type,
        JobStatus status,
        int priority,
        int attemptCount,
        int maxAttempts,
        int payloadSchemaVersion,
        JsonNode payload,
        Instant nextExecutionAt,
        Instant createdAt,
        Instant updatedAt,
        Instant startedAt,
        Instant completedAt,
        Instant cancelRequestedAt,
        String lastError,
        long version) {

    public static JobResponse from(Job job, JsonCodec jsonCodec) {
        return new JobResponse(
                job.id(),
                job.tenantId(),
                job.type(),
                job.status(),
                job.priority(),
                job.attemptCount(),
                job.maxAttempts(),
                job.payloadSchemaVersion(),
                jsonCodec.readTree(job.payload()),
                job.nextExecutionAt(),
                job.createdAt(),
                job.updatedAt(),
                job.startedAt(),
                job.completedAt(),
                job.cancelRequestedAt(),
                job.lastError(),
                job.version());
    }
}
