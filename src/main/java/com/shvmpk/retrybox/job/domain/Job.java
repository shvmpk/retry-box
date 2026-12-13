package com.shvmpk.retrybox.job.domain;

import java.time.Instant;
import java.util.UUID;

public record Job(
        UUID id,
        String tenantId,
        JobType type,
        String payload,
        int payloadSchemaVersion,
        String payloadHash,
        JobStatus status,
        int priority,
        int attemptCount,
        int maxAttempts,
        Instant nextExecutionAt,
        Instant createdAt,
        Instant updatedAt,
        Instant startedAt,
        Instant completedAt,
        String lockedBy,
        Instant leaseExpiresAt,
        long claimGeneration,
        String idempotencyKey,
        Instant cancelRequestedAt,
        String lastError,
        long version) {

    public boolean isCancellationRequested() {
        return cancelRequestedAt != null;
    }
}
