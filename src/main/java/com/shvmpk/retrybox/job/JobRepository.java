package com.shvmpk.retrybox.job;

import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobAttempt;
import com.shvmpk.retrybox.job.domain.JobCompletion;
import com.shvmpk.retrybox.job.domain.JobEvent;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.LeaseRenewal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface JobRepository {

    Job insert(Job job, JobEvent event);

    Optional<Job> findById(UUID id);

    Optional<Job> findByIdAndTenant(UUID id, String tenantId);

    Optional<Job> findByTenantAndIdempotencyKey(String tenantId, String idempotencyKey);

    JobPage findPage(JobFilter filter);

    Optional<ClaimedJob> claimNext(Instant now, String workerId, Duration leaseDuration);

    Optional<ClaimedJob> claimById(UUID jobId, Instant now, String workerId, Duration leaseDuration);

    boolean complete(JobCompletion completion);

    LeaseRenewal renewLease(UUID jobId, long claimGeneration, String workerId, Instant leaseExpiresAt, Instant now);

    void markAttemptStale(UUID jobId, long claimGeneration, Instant now, String reason);

    Optional<Job> releaseClaim(UUID jobId, long claimGeneration, String workerId, Instant now);

    List<Job> recoverExpiredLeases(Instant now, int batchSize);

    List<Job> promoteDueRetries(Instant now, int batchSize);

    Optional<Job> cancelPendingOrRetryWait(UUID jobId, String tenantId, Instant now);

    Optional<Job> requestCancellation(UUID jobId, String tenantId, Instant now);

    Optional<Job> manualRetry(UUID jobId, String tenantId, Instant now, int additionalAttempts);

    long countByStatus(JobStatus status);

    long countPendingByTenant(String tenantId);

    Optional<Instant> oldestPendingCreatedAt();

    List<JobAttempt> findAttempts(UUID jobId);

    List<JobEvent> findEvents(UUID jobId);
}
