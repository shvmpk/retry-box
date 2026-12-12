package com.shvmpk.retrybox.job;

import java.time.Instant;

public record JobSubmissionCommand(
        String tenantId,
        JobType type,
        String payload,
        Integer payloadSchemaVersion,
        Integer priority,
        Integer maxAttempts,
        Instant scheduledAt,
        String idempotencyKey) {}
