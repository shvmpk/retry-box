package com.shvmpk.retrybox.job.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

public record JobCompletion(
        UUID jobId,
        long claimGeneration,
        String workerId,
        UUID attemptId,
        JobStatus nextStatus,
        Instant completedAt,
        Instant nextExecutionAt,
        String lastError,
        String errorType,
        String errorMessage,
        AttemptOutcome attemptOutcome,
        Duration executionDuration,
        Instant now) {}
