package com.shvmpk.retrybox.support;

import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import java.time.Instant;
import java.util.UUID;

public final class JobFixtures {

    public static final String TENANT = "tenant-a";
    public static final String WORKER = "worker-1";

    private JobFixtures() {}

    public static Job pending(String payload, int maxAttempts, Instant now) {
        return job(
                UUID.randomUUID(),
                JobType.EMAIL_NOTIFICATION,
                payload,
                JobStatus.PENDING,
                0,
                maxAttempts,
                now,
                now,
                null,
                null,
                null,
                0L);
    }

    public static Job job(
            UUID id,
            JobType type,
            String payload,
            JobStatus status,
            int attemptCount,
            int maxAttempts,
            Instant nextExecutionAt,
            Instant createdAt,
            String idempotencyKey,
            Instant cancelRequestedAt,
            String lockedBy,
            long claimGeneration) {
        return new Job(
                id,
                TENANT,
                type,
                payload,
                1,
                "hash-" + id,
                status,
                100,
                attemptCount,
                maxAttempts,
                nextExecutionAt,
                createdAt,
                createdAt,
                status == JobStatus.RUNNING ? createdAt : null,
                status.isTerminal() ? createdAt : null,
                lockedBy,
                lockedBy == null ? null : createdAt.plusSeconds(30),
                claimGeneration,
                idempotencyKey,
                cancelRequestedAt,
                null,
                0L);
    }

    public static ClaimedJob claimed(Job job) {
        return new ClaimedJob(job, UUID.randomUUID(), job.attemptCount());
    }
}
