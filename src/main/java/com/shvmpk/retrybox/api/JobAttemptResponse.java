package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.JobAttempt;
import java.time.Instant;
import java.util.UUID;

public record JobAttemptResponse(
        UUID id,
        int attemptNumber,
        String workerId,
        Instant startedAt,
        Instant finishedAt,
        AttemptOutcome outcome,
        String errorType,
        String errorMessage,
        Long durationMs) {

    public static JobAttemptResponse from(JobAttempt attempt) {
        return new JobAttemptResponse(
                attempt.id(),
                attempt.attemptNumber(),
                attempt.workerId(),
                attempt.startedAt(),
                attempt.finishedAt(),
                attempt.outcome(),
                attempt.errorType(),
                attempt.errorMessage(),
                attempt.durationMs());
    }
}
