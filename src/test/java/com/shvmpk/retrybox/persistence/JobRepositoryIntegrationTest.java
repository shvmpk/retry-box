package com.shvmpk.retrybox.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shvmpk.retrybox.job.DuplicateIdempotencyKeyException;
import com.shvmpk.retrybox.job.JobFilter;
import com.shvmpk.retrybox.job.JobPage;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobAttempt;
import com.shvmpk.retrybox.job.domain.JobCompletion;
import com.shvmpk.retrybox.job.domain.JobEvent;
import com.shvmpk.retrybox.job.domain.JobEventType;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.job.domain.LeaseRenewal;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(properties = {"retrybox.worker.enabled=false", "retrybox.messaging.enabled=false"})
class JobRepositoryIntegrationTest extends PostgresTestSupport {

    private static final Instant NOW = Instant.parse("2026-05-01T10:00:00Z");
    private static final Duration LEASE = Duration.ofSeconds(30);

    @Autowired
    private JobRepository repository;

    @Autowired
    private JdbcClient jdbcClient;

    @Test
    void claimsHighestPriorityDueJobAndCreatesAttemptAndEvent() {
        Job low = insertPending("low", 200, NOW, 5);
        Job high = insertPending("high", 10, NOW, 5);
        Job future = insertPending("future", 1, NOW.plusSeconds(60), 5);

        Optional<ClaimedJob> first = repository.claimNext(NOW, "worker-a", LEASE);
        Optional<ClaimedJob> second = repository.claimNext(NOW, "worker-a", LEASE);
        Optional<ClaimedJob> third = repository.claimNext(NOW, "worker-a", LEASE);

        assertThat(first).isPresent();
        assertThat(first.get().job().id()).isEqualTo(high.id());
        assertThat(first.get().job().status()).isEqualTo(JobStatus.RUNNING);
        assertThat(first.get().job().attemptCount()).isEqualTo(1);
        assertThat(first.get().job().claimGeneration()).isEqualTo(1);
        assertThat(first.get().job().lockedBy()).isEqualTo("worker-a");
        assertThat(first.get().job().leaseExpiresAt()).isEqualTo(NOW.plus(LEASE));

        assertThat(second).isPresent();
        assertThat(second.get().job().id()).isEqualTo(low.id());
        assertThat(third).isEmpty();
        assertThat(repository.findById(future.id()).orElseThrow().status()).isEqualTo(JobStatus.PENDING);

        List<JobAttempt> attempts = repository.findAttempts(high.id());
        assertThat(attempts).hasSize(1);
        assertThat(attempts.get(0).attemptNumber()).isEqualTo(1);
        assertThat(attempts.get(0).outcome()).isNull();
        assertThat(repository.findEvents(high.id()))
                .extracting(JobEvent::eventType)
                .containsExactly(JobEventType.SUBMITTED.name(), JobEventType.CLAIMED.name());
    }

    @Test
    void claimsOnlyTheRequestedDueJobById() {
        Job target = insertPending("target", 100, NOW, 5);
        Job other = insertPending("other", 1, NOW, 5);
        Job future = insertPending("future", 1, NOW.plusSeconds(60), 5);

        Optional<ClaimedJob> claim = repository.claimById(target.id(), NOW, "worker-a", LEASE);

        assertThat(claim).isPresent();
        assertThat(claim.get().job().id()).isEqualTo(target.id());
        assertThat(claim.get().job().status()).isEqualTo(JobStatus.RUNNING);
        assertThat(claim.get().job().attemptCount()).isEqualTo(1);
        assertThat(claim.get().job().claimGeneration()).isEqualTo(1);
        assertThat(repository.findById(other.id()).orElseThrow().status()).isEqualTo(JobStatus.PENDING);
        assertThat(repository.findById(future.id()).orElseThrow().status()).isEqualTo(JobStatus.PENDING);
        assertThat(repository.claimById(future.id(), NOW, "worker-a", LEASE)).isEmpty();
        assertThat(repository.claimById(target.id(), NOW, "worker-b", LEASE)).isEmpty();
        assertThat(repository.findAttempts(target.id())).hasSize(1);
        assertThat(repository.findEvents(target.id()))
                .extracting(JobEvent::eventType)
                .containsExactly(JobEventType.SUBMITTED.name(), JobEventType.CLAIMED.name());
    }

    @Test
    void concurrentClaimsByIdAllowExactlyOneOwner() throws Exception {
        Job job = insertPending("targeted-race", 100, NOW, 5);
        int workers = 8;
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Optional<ClaimedJob>>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < workers; index++) {
                String workerId = "worker-" + index;
                futures.add(executor.submit(() -> {
                    start.await();
                    return repository.claimById(job.id(), NOW, workerId, LEASE);
                }));
            }
            start.countDown();

            List<ClaimedJob> claims = new ArrayList<>();
            for (Future<Optional<ClaimedJob>> future : futures) {
                future.get(30, TimeUnit.SECONDS).ifPresent(claims::add);
            }
            assertThat(claims).hasSize(1);
            assertThat(claims.get(0).job().id()).isEqualTo(job.id());
        } finally {
            executor.shutdownNow();
        }

        assertThat(repository.countByStatus(JobStatus.RUNNING)).isEqualTo(1);
        assertThat(repository.findAttempts(job.id())).hasSize(1);
    }

    @Test
    void concurrentWorkersClaimEachJobAtMostOnce() throws Exception {
        int jobCount = 100;
        int workers = 8;
        for (int index = 0; index < jobCount; index++) {
            insertPending("job-" + index, 100, NOW, 5);
        }

        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Set<UUID>>> futures = new ArrayList<>();
        try {
            for (int worker = 0; worker < workers; worker++) {
                String workerId = "worker-" + worker;
                futures.add(executor.submit(() -> {
                    start.await();
                    Set<UUID> claimed = new HashSet<>();
                    while (true) {
                        Optional<ClaimedJob> next = repository.claimNext(NOW, workerId, LEASE);
                        if (next.isEmpty()) {
                            return claimed;
                        }
                        UUID id = next.get().job().id();
                        if (!claimed.add(id)) {
                            throw new AssertionError("Job claimed twice by " + workerId + ": " + id);
                        }
                    }
                }));
            }
            start.countDown();

            Set<UUID> allClaimed = new HashSet<>();
            for (Future<Set<UUID>> future : futures) {
                for (UUID id : future.get(30, TimeUnit.SECONDS)) {
                    if (!allClaimed.add(id)) {
                        throw new AssertionError("Job claimed by two workers: " + id);
                    }
                }
            }
            assertThat(allClaimed).hasSize(jobCount);
        } finally {
            executor.shutdownNow();
        }

        assertThat(repository.countByStatus(JobStatus.RUNNING)).isEqualTo(jobCount);
        assertThat(repository.countByStatus(JobStatus.PENDING)).isZero();
    }

    @Test
    void fencesStaleWorkerAfterLeaseRecovery() {
        Job job = insertPending("fencing", 100, NOW, 5);
        ClaimedJob firstClaim = repository.claimNext(NOW, "worker-a", LEASE).orElseThrow();
        expireLease(job.id(), NOW);

        List<Job> recovered = repository.recoverExpiredLeases(NOW, 10);

        assertThat(recovered).hasSize(1);
        Job recoveredJob = recovered.get(0);
        assertThat(recoveredJob.status()).isEqualTo(JobStatus.PENDING);
        assertThat(recoveredJob.claimGeneration()).isEqualTo(2);

        boolean staleApplied = repository.complete(completion(
                firstClaim.job(), JobStatus.COMPLETED, AttemptOutcome.SUCCEEDED, null, NOW, UUID.randomUUID()));
        assertThat(staleApplied).isFalse();
        assertThat(repository.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.PENDING);
        assertThat(repository.findEvents(job.id()))
                .extracting(JobEvent::eventType)
                .contains(JobEventType.LEASE_EXPIRED.name(), JobEventType.STALE_RESULT_REJECTED.name());

        ClaimedJob secondClaim = repository.claimNext(NOW, "worker-b", LEASE).orElseThrow();
        assertThat(secondClaim.job().claimGeneration()).isEqualTo(3);
        assertThat(secondClaim.attemptNumber()).isEqualTo(2);
        boolean applied = repository.complete(completion(
                secondClaim.job(), JobStatus.COMPLETED, AttemptOutcome.SUCCEEDED, null, NOW, secondClaim.attemptId()));

        assertThat(applied).isTrue();
        assertThat(repository.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(repository.findAttempts(job.id()))
                .extracting(JobAttempt::outcome)
                .containsExactlyInAnyOrder(AttemptOutcome.ABANDONED, AttemptOutcome.SUCCEEDED);
    }

    @Test
    void promotesDueRetriesAndReclaimsThem() {
        Job job = insertPending("retry", 100, NOW, 5);
        ClaimedJob claim = repository.claimNext(NOW, "worker-a", LEASE).orElseThrow();
        Instant retryAt = NOW.plusSeconds(5);

        assertThat(repository.complete(completion(
                        claim.job(), JobStatus.RETRY_WAIT, AttemptOutcome.FAILED, retryAt, NOW, claim.attemptId())))
                .isTrue();
        assertThat(repository.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.RETRY_WAIT);

        assertThat(repository.promoteDueRetries(NOW, 10)).isEmpty();
        assertThat(repository.promoteDueRetries(retryAt, 10)).hasSize(1);
        assertThat(repository.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.PENDING);

        Optional<ClaimedJob> secondClaim = repository.claimNext(retryAt, "worker-b", LEASE);
        assertThat(secondClaim).isPresent();
        assertThat(secondClaim.get().attemptNumber()).isEqualTo(2);
    }

    @Test
    void recoversExhaustedJobAsDeadAndCancelledJobAsCancelled() {
        Job exhausted = insertPending("exhausted", 100, NOW, 1);
        repository.claimNext(NOW, "worker-a", LEASE).orElseThrow();
        expireLease(exhausted.id(), NOW);
        repository.recoverExpiredLeases(NOW, 10);

        Job dead = repository.findById(exhausted.id()).orElseThrow();
        assertThat(dead.status()).isEqualTo(JobStatus.DEAD);
        assertThat(dead.completedAt()).isNotNull();

        Job cancelled = insertPending("cancelled", 100, NOW, 5);
        repository.claimNext(NOW, "worker-b", LEASE).orElseThrow();
        repository.requestCancellation(cancelled.id(), JobFixtures.TENANT, NOW);
        expireLease(cancelled.id(), NOW);
        repository.recoverExpiredLeases(NOW, 10);

        Job cancelledJob = repository.findById(cancelled.id()).orElseThrow();
        assertThat(cancelledJob.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(cancelledJob.completedAt()).isNotNull();
    }

    @Test
    void manualRetryExtendsBudgetAndPreservesHistory() {
        Job job = insertPending("manual", 100, NOW, 1);
        ClaimedJob claim = repository.claimNext(NOW, "worker-a", LEASE).orElseThrow();
        repository.complete(
                completion(claim.job(), JobStatus.DEAD, AttemptOutcome.FAILED, null, NOW, claim.attemptId()));

        Optional<Job> retried = repository.manualRetry(job.id(), JobFixtures.TENANT, NOW.plusSeconds(10), 3);

        assertThat(retried).isPresent();
        assertThat(retried.get().status()).isEqualTo(JobStatus.PENDING);
        assertThat(retried.get().attemptCount()).isEqualTo(1);
        assertThat(retried.get().maxAttempts()).isEqualTo(4);
        assertThat(retried.get().completedAt()).isNull();
        assertThat(repository.findAttempts(job.id())).hasSize(1);
        assertThat(repository.findEvents(job.id()))
                .extracting(JobEvent::eventType)
                .contains(JobEventType.DEAD.name(), JobEventType.MANUAL_RETRY.name());
    }

    @Test
    void enforcesIdempotencyKeyUniquenessPerTenant() {
        Job job = insertPending("idem-1", 100, NOW, 5);
        assertThat(repository.findByTenantAndIdempotencyKey(JobFixtures.TENANT, "idem-1"))
                .isPresent();

        Job duplicate = JobFixtures.job(
                UUID.randomUUID(),
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Hi\"}",
                JobStatus.PENDING,
                0,
                5,
                NOW,
                NOW,
                "idem-1",
                null,
                null,
                0L);
        assertThatThrownBy(() -> repository.insert(duplicate, submittedEvent(duplicate, NOW)))
                .isInstanceOf(DuplicateIdempotencyKeyException.class);

        Job otherTenant = JobFixtures.job(
                UUID.randomUUID(),
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Hi\"}",
                JobStatus.PENDING,
                0,
                5,
                NOW,
                NOW,
                "idem-1",
                null,
                null,
                0L);
        otherTenant = withTenant(otherTenant, "tenant-b");
        assertThat(repository.insert(otherTenant, submittedEvent(otherTenant, NOW)))
                .isNotNull();

        assertThat(job.id()).isNotEqualTo(otherTenant.id());
    }

    @Test
    void renewsLeaseOnlyForCurrentOwner() {
        insertPending("lease", 100, NOW, 5);
        ClaimedJob claim = repository.claimNext(NOW, "worker-a", LEASE).orElseThrow();
        Instant renewedUntil = NOW.plusSeconds(60);

        LeaseRenewal renewal = repository.renewLease(
                claim.job().id(), claim.job().claimGeneration(), "worker-a", renewedUntil, NOW.plusSeconds(10));
        assertThat(renewal.renewed()).isTrue();
        assertThat(renewal.cancellationRequested()).isFalse();

        LeaseRenewal fenced = repository.renewLease(
                claim.job().id(), claim.job().claimGeneration(), "worker-b", renewedUntil, NOW.plusSeconds(20));
        assertThat(fenced.renewed()).isFalse();
    }

    @Test
    void listsJobsWithStatusAndTypeFilters() {
        insertPending("one", 100, NOW, 5);
        Job report = JobFixtures.job(
                UUID.randomUUID(),
                JobType.REPORT_GENERATION,
                "{\"reportId\":\"r-1\",\"format\":\"PDF\"}",
                JobStatus.PENDING,
                0,
                5,
                NOW,
                NOW,
                null,
                null,
                null,
                0L);
        repository.insert(report, submittedEvent(report, NOW));
        repository.claimNext(NOW, "worker-a", LEASE);

        JobPage byType = repository.findPage(new JobFilter(JobFixtures.TENANT, null, JobType.REPORT_GENERATION, 0, 10));
        assertThat(byType.totalElements()).isEqualTo(1);
        assertThat(byType.items()).extracting(Job::id).containsExactly(report.id());

        JobPage running = repository.findPage(new JobFilter(JobFixtures.TENANT, JobStatus.RUNNING, null, 0, 10));
        assertThat(running.totalElements()).isEqualTo(1);

        JobPage otherTenant = repository.findPage(new JobFilter("tenant-b", null, null, 0, 10));
        assertThat(otherTenant.totalElements()).isZero();
    }

    private Job insertPending(String idempotencyKey, int priority, Instant nextExecutionAt, int maxAttempts) {
        Job job = JobFixtures.job(
                UUID.randomUUID(),
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Welcome\"}",
                JobStatus.PENDING,
                0,
                maxAttempts,
                nextExecutionAt,
                NOW,
                idempotencyKey,
                null,
                null,
                0L);
        Job withPriority = new Job(
                job.id(),
                job.tenantId(),
                job.type(),
                job.payload(),
                job.payloadSchemaVersion(),
                job.payloadHash(),
                job.status(),
                priority,
                job.attemptCount(),
                job.maxAttempts(),
                job.nextExecutionAt(),
                job.createdAt(),
                job.updatedAt(),
                job.startedAt(),
                job.completedAt(),
                job.lockedBy(),
                job.leaseExpiresAt(),
                job.claimGeneration(),
                job.idempotencyKey(),
                job.cancelRequestedAt(),
                job.lastError(),
                job.version());
        return repository.insert(withPriority, submittedEvent(withPriority, NOW));
    }

    private static JobEvent submittedEvent(Job job, Instant occurredAt) {
        return new JobEvent(null, job.id(), JobEventType.SUBMITTED.name(), null, JobStatus.PENDING, occurredAt, "{}");
    }

    private void expireLease(UUID jobId, Instant now) {
        jdbcClient
                .sql("UPDATE jobs SET lease_expires_at = :expiredAt WHERE id = :id")
                .param("expiredAt", java.sql.Timestamp.from(now.minusSeconds(1)))
                .param("id", jobId)
                .update();
    }

    private static JobCompletion completion(
            Job job,
            JobStatus status,
            AttemptOutcome outcome,
            Instant nextExecutionAt,
            Instant completedAt,
            UUID attemptId) {
        boolean failed = outcome == AttemptOutcome.FAILED;
        return new JobCompletion(
                job.id(),
                job.claimGeneration(),
                job.lockedBy(),
                attemptId,
                status,
                completedAt,
                nextExecutionAt,
                failed ? "RuntimeException: simulated failure" : null,
                failed ? "RuntimeException" : null,
                failed ? "simulated failure" : null,
                outcome,
                Duration.ofMillis(25),
                completedAt);
    }

    private static Job withTenant(Job job, String tenantId) {
        return new Job(
                job.id(),
                tenantId,
                job.type(),
                job.payload(),
                job.payloadSchemaVersion(),
                job.payloadHash(),
                job.status(),
                job.priority(),
                job.attemptCount(),
                job.maxAttempts(),
                job.nextExecutionAt(),
                job.createdAt(),
                job.updatedAt(),
                job.startedAt(),
                job.completedAt(),
                job.lockedBy(),
                job.leaseExpiresAt(),
                job.claimGeneration(),
                job.idempotencyKey(),
                job.cancelRequestedAt(),
                job.lastError(),
                job.version());
    }
}
