package com.shvmpk.retrybox.job.domain;

import java.time.Instant;
import java.util.UUID;

public record JobAttempt(
        UUID id,
        UUID jobId,
        int attemptNumber,
        String workerId,
        long claimGeneration,
        Instant startedAt,
        Instant finishedAt,
        AttemptOutcome outcome,
        String errorType,
        String errorMessage,
        Long durationMs) {}
