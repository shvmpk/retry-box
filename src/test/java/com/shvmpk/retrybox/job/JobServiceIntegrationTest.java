package com.shvmpk.retrybox.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shvmpk.retrybox.job.application.IdempotencyConflictException;
import com.shvmpk.retrybox.job.application.JobNotFoundException;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.InvalidJobStateException;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobCompletion;
import com.shvmpk.retrybox.job.domain.JobEvent;
import com.shvmpk.retrybox.job.domain.JobEventType;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=false",
            "retrybox.messaging.enabled=false",
            "retrybox.tenants.allowed=demo,tenant-b"
        })
class JobServiceIntegrationTest extends PostgresTestSupport {

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository repository;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void submitsReadsAndListsJobsWithinTenant() {
        JobSubmissionResult result = jobService.submit(emailCommand("user@example.com", "Welcome"));

        assertThat(result.replay()).isFalse();
        Job job = result.job();
        assertThat(job.status()).isEqualTo(JobStatus.PENDING);
        assertThat(job.attemptCount()).isZero();
        assertThat(objectMapper.readTree(job.payload()))
                .isEqualTo(objectMapper.readTree("{\"recipient\":\"user@example.com\",\"subject\":\"Welcome\"}"));

        assertThat(jobService.get(JobFixtures.TENANT, job.id()).id()).isEqualTo(job.id());
        assertThat(jobService.list(JobFixtures.TENANT, null, null, 0, 20).items())
                .extracting(Job::id)
                .containsExactly(job.id());
        assertThat(jobService.list("tenant-b", null, null, 0, 20).items()).isEmpty();
        assertThatThrownBy(() -> jobService.get("tenant-b", job.id())).isInstanceOf(JobNotFoundException.class);
    }

    @Test
    void replaysIdenticalRequestWithoutCreatingAnotherJob() throws InterruptedException {
        JobSubmissionResult first = jobService.submit(emailCommand("user@example.com", "Welcome"));
        JobSubmissionResult second = jobService.submit(emailCommand("user@example.com", "Welcome"));

        assertThat(second.replay()).isTrue();
        assertThat(second.job().id()).isEqualTo(first.job().id());
        assertThat(repository
                        .findPage(new JobFilter(JobFixtures.TENANT, null, null, 0, 10))
                        .totalElements())
                .isEqualTo(1);
    }

    @Test
    void rejectsSameKeyWithDifferentPayload() {
        jobService.submit(emailCommand("user@example.com", "Welcome"));

        assertThatThrownBy(() -> jobService.submit(emailCommand("other@example.com", "Welcome")))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void concurrentIdenticalSubmissionsConvergeOnOneJob() throws Exception {
        int threads = 6;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<JobSubmissionResult>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < threads; index++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return jobService.submit(emailCommand("user@example.com", "Welcome"));
                }));
            }
            start.countDown();

            Set<UUID> ids = ConcurrentHashMap.newKeySet();
            int replays = 0;
            for (Future<JobSubmissionResult> future : futures) {
                JobSubmissionResult result = future.get(20, TimeUnit.SECONDS);
                ids.add(result.job().id());
                if (result.replay()) {
                    replays++;
                }
            }
            assertThat(ids).hasSize(1);
            assertThat(replays).isEqualTo(threads - 1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentSubmissionsWithDifferentPayloadsProduceOneWinner() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<JobSubmissionResult> first = executor.submit(() -> {
                start.await();
                return jobService.submit(emailCommand("first@example.com", "Welcome"));
            });
            Future<JobSubmissionResult> second = executor.submit(() -> {
                start.await();
                return jobService.submit(emailCommand("second@example.com", "Welcome"));
            });
            start.countDown();

            int conflicts = 0;
            int successes = 0;
            for (Future<JobSubmissionResult> future : List.of(first, second)) {
                try {
                    future.get(20, TimeUnit.SECONDS);
                    successes++;
                } catch (java.util.concurrent.ExecutionException exception) {
                    assertThat(exception.getCause()).isInstanceOf(IdempotencyConflictException.class);
                    conflicts++;
                }
            }
            assertThat(successes).isEqualTo(1);
            assertThat(conflicts).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void acceptsOneHundredSimultaneousSubmissionsWithoutLoss() throws Exception {
        int submissions = 100;
        ExecutorService executor = Executors.newFixedThreadPool(submissions);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<JobSubmissionResult>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < submissions; index++) {
                int position = index;
                futures.add(executor.submit(() -> {
                    start.await();
                    return jobService.submit(new JobSubmissionCommand(
                            JobFixtures.TENANT,
                            JobType.EMAIL_NOTIFICATION,
                            "{\"recipient\":\"user%d@example.com\",\"subject\":\"Burst\"}".formatted(position),
                            null,
                            null,
                            null,
                            null,
                            "burst-" + position));
                }));
            }
            start.countDown();

            Set<UUID> ids = ConcurrentHashMap.newKeySet();
            for (Future<JobSubmissionResult> future : futures) {
                JobSubmissionResult result = future.get(60, TimeUnit.SECONDS);
                assertThat(result.replay()).isFalse();
                assertThat(result.job().status()).isEqualTo(JobStatus.PENDING);
                ids.add(result.job().id());
            }
            assertThat(ids).hasSize(submissions);
        } finally {
            executor.shutdownNow();
        }

        assertThat(repository
                        .findPage(new JobFilter(JobFixtures.TENANT, null, null, 0, submissions))
                        .totalElements())
                .isEqualTo(submissions);
        assertThat(repository.countByStatus(JobStatus.PENDING)).isEqualTo(submissions);
    }

    @Test
    void cancelsPendingJobImmediately() {
        Job job = jobService.submit(emailCommand("user@example.com", "Welcome")).job();

        Job cancelled = jobService.cancel(JobFixtures.TENANT, job.id());

        assertThat(cancelled.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(cancelled.completedAt()).isNotNull();
        assertThat(jobService.attempts(JobFixtures.TENANT, job.id())).isEmpty();
        assertThat(jobService.events(JobFixtures.TENANT, job.id()))
                .extracting(JobEvent::eventType)
                .containsExactly(JobEventType.SUBMITTED.name(), JobEventType.CANCELLED.name());
    }

    @Test
    void requestsCooperativeCancellationForRunningJob() {
        Job job = jobService.submit(emailCommand("user@example.com", "Welcome")).job();
        ClaimedJob claim = repository
                .claimNext(Instant.now(), "worker-a", Duration.ofSeconds(30))
                .orElseThrow();

        Job cancelled = jobService.cancel(JobFixtures.TENANT, job.id());
        Job cancelledAgain = jobService.cancel(JobFixtures.TENANT, job.id());

        assertThat(claim.job().id()).isEqualTo(job.id());
        assertThat(cancelled.status()).isEqualTo(JobStatus.RUNNING);
        assertThat(cancelled.cancelRequestedAt()).isNotNull();
        assertThat(cancelledAgain.cancelRequestedAt()).isEqualTo(cancelled.cancelRequestedAt());
        assertThat(jobService.events(JobFixtures.TENANT, job.id()))
                .filteredOn(event -> event.eventType().equals(JobEventType.CANCEL_REQUESTED.name()))
                .hasSize(1);
    }

    @Test
    void manuallyRetriesDeadJobAndRejectsOtherStates() {
        Job job = jobService.submit(emailCommand("user@example.com", "Welcome")).job();
        ClaimedJob claim = repository
                .claimNext(Instant.now(), "worker-a", Duration.ofSeconds(30))
                .orElseThrow();
        repository.complete(new JobCompletion(
                claim.job().id(),
                claim.job().claimGeneration(),
                claim.job().lockedBy(),
                claim.attemptId(),
                JobStatus.DEAD,
                Instant.now(),
                null,
                "PermanentJobException: invalid",
                "PermanentJobException",
                "invalid",
                AttemptOutcome.FAILED,
                Duration.ofMillis(10),
                Instant.now()));

        Job retried = jobService.retry(JobFixtures.TENANT, job.id());

        assertThat(retried.status()).isEqualTo(JobStatus.PENDING);
        assertThat(retried.maxAttempts()).isEqualTo(claim.job().attemptCount() + 3);
        assertThat(retried.attemptCount()).isEqualTo(1);
        assertThatThrownBy(() -> jobService.retry(JobFixtures.TENANT, job.id()))
                .isInstanceOf(InvalidJobStateException.class);
    }

    @Test
    void appliesPerTypeRetryDefaultsWhenBudgetIsOmitted() {
        Job email =
                jobService.submit(emailCommand("user@example.com", "Welcome")).job();
        assertThat(email.maxAttempts()).isEqualTo(8);

        Job report = jobService
                .submit(new JobSubmissionCommand(
                        JobFixtures.TENANT,
                        JobType.REPORT_GENERATION,
                        "{\"reportId\":\"report-1\",\"format\":\"PDF\"}",
                        null,
                        null,
                        null,
                        null,
                        "report-1"))
                .job();
        assertThat(report.maxAttempts()).isEqualTo(3);
    }

    @Test
    void validatesAdmissionRules() {
        JobSubmissionCommand tooLarge = new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.EMAIL_NOTIFICATION,
                "{\"data\":\"" + "x".repeat(70000) + "\"}",
                null,
                null,
                null,
                null,
                null);
        assertThatThrownBy(() -> jobService.submit(tooLarge)).isInstanceOf(IllegalArgumentException.class);

        JobSubmissionCommand tooManyAttempts = new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Welcome\"}",
                null,
                null,
                100,
                null,
                null);
        assertThatThrownBy(() -> jobService.submit(tooManyAttempts)).isInstanceOf(IllegalArgumentException.class);

        JobSubmissionCommand badTenant = new JobSubmissionCommand(
                "not a valid tenant!",
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Welcome\"}",
                null,
                null,
                null,
                null,
                null);
        assertThatThrownBy(() -> jobService.submit(badTenant)).isInstanceOf(IllegalArgumentException.class);
    }

    private static JobSubmissionCommand emailCommand(String recipient, String subject) {
        return new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"" + recipient + "\",\"subject\":\"" + subject + "\"}",
                null,
                null,
                null,
                null,
                "welcome-email");
    }
}
