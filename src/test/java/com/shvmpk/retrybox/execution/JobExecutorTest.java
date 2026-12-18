package com.shvmpk.retrybox.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobMetrics;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobCompletion;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.recovery.LeaseGuard;
import com.shvmpk.retrybox.recovery.LeaseManager;
import com.shvmpk.retrybox.retry.FailureClassifier;
import com.shvmpk.retrybox.retry.PermanentJobException;
import com.shvmpk.retrybox.retry.RetryPolicy;
import com.shvmpk.retrybox.retry.RetryableJobException;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class JobExecutorTest {

    private static final Instant NOW = Instant.parse("2026-05-01T10:00:00Z");

    @Mock
    private JobRepository repository;

    @Mock
    private JobHandlerRegistry handlerRegistry;

    @Mock
    private LeaseManager leaseManager;

    @Mock
    private LeaseGuard leaseGuard;

    @Mock
    private JobMetrics metrics;

    @Mock
    private ObjectProvider<JobExecutionPolicy> executionPolicies;

    private JobExecutor executor;
    private WorkerState workerState;

    @BeforeEach
    void setUp() {
        RetryBoxProperties properties = TestProperties.defaults();
        RetryPolicy retryPolicy = new RetryPolicy(properties, new Random(1));
        JsonCodec jsonCodec = new JsonCodec(new ObjectMapper());
        workerState = new WorkerState();
        workerState.start();
        executor = new JobExecutor(
                repository,
                handlerRegistry,
                new FailureClassifier(),
                retryPolicy,
                leaseManager,
                workerState,
                metrics,
                jsonCodec,
                executionPolicies,
                Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(leaseManager.manage(any(), any())).thenReturn(leaseGuard);
        lenient().when(repository.complete(any())).thenReturn(true);
        lenient().when(executionPolicies.orderedStream()).thenReturn(Stream.empty());
    }

    @Test
    void recordsSuccessfulCompletion() {
        stubHandler(context -> {});
        ClaimedJob claimedJob = claimedJob(1, 3);

        executor.execute(claimedJob);

        JobCompletion completion = captureCompletion();
        assertThat(completion.nextStatus()).isEqualTo(JobStatus.COMPLETED);
        assertThat(completion.attemptOutcome()).isEqualTo(AttemptOutcome.SUCCEEDED);
        assertThat(completion.completedAt()).isEqualTo(NOW);
        assertThat(completion.lastError()).isNull();
        verify(metrics)
                .attemptFinished(
                        JobType.EMAIL_NOTIFICATION,
                        JobStatus.COMPLETED,
                        AttemptOutcome.SUCCEEDED,
                        completion.executionDuration());
    }

    @Test
    void schedulesTransientFailureWithBackoff() {
        stubHandler(context -> {
            throw new RetryableJobException("provider timeout");
        });
        ClaimedJob claimedJob = claimedJob(1, 3);

        executor.execute(claimedJob);

        JobCompletion completion = captureCompletion();
        assertThat(completion.nextStatus()).isEqualTo(JobStatus.RETRY_WAIT);
        assertThat(completion.attemptOutcome()).isEqualTo(AttemptOutcome.FAILED);
        assertThat(completion.nextExecutionAt()).isAfter(NOW.plusMillis(1500)).isBefore(NOW.plusMillis(2500));
        assertThat(completion.lastError()).contains("provider timeout");
        assertThat(completion.errorType()).isEqualTo("RetryableJobException");
    }

    @Test
    void movesPermanentFailureDirectlyToDead() {
        stubHandler(context -> {
            throw new PermanentJobException("invalid destination");
        });
        ClaimedJob claimedJob = claimedJob(1, 5);

        executor.execute(claimedJob);

        JobCompletion completion = captureCompletion();
        assertThat(completion.nextStatus()).isEqualTo(JobStatus.DEAD);
        assertThat(completion.completedAt()).isEqualTo(NOW);
        assertThat(completion.attemptOutcome()).isEqualTo(AttemptOutcome.FAILED);
    }

    @Test
    void movesExhaustedAttemptsToDead() {
        stubHandler(context -> {
            throw new RuntimeException("still unavailable");
        });
        ClaimedJob claimedJob = claimedJob(3, 3);

        executor.execute(claimedJob);

        assertThat(captureCompletion().nextStatus()).isEqualTo(JobStatus.DEAD);
    }

    @Test
    void recordsCancellation() {
        stubHandler(context -> {
            throw new JobCancelledException("cancelled");
        });

        executor.execute(claimedJob(1, 3));

        JobCompletion completion = captureCompletion();
        assertThat(completion.nextStatus()).isEqualTo(JobStatus.CANCELLED);
        assertThat(completion.attemptOutcome()).isEqualTo(AttemptOutcome.CANCELLED);
    }

    @Test
    void releasesClaimWhenShutdownInterruptsExecution() {
        workerState.beginStopping();
        stubHandler(context -> {
            throw new InterruptedException("shutdown");
        });
        ClaimedJob claimedJob = claimedJob(1, 3);
        when(repository.releaseClaim(
                        claimedJob.job().id(), claimedJob.job().claimGeneration(), JobFixtures.WORKER, NOW))
                .thenReturn(Optional.of(claimedJob.job()));

        executor.execute(claimedJob);

        verify(repository)
                .releaseClaim(claimedJob.job().id(), claimedJob.job().claimGeneration(), JobFixtures.WORKER, NOW);
        verify(repository, never()).complete(any());
        verify(metrics)
                .attemptFinished(
                        org.mockito.ArgumentMatchers.eq(JobType.EMAIL_NOTIFICATION),
                        org.mockito.ArgumentMatchers.eq(JobStatus.PENDING),
                        org.mockito.ArgumentMatchers.eq(AttemptOutcome.ABANDONED),
                        any());
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void recordsStaleResultWhenFenced() {
        stubHandler(context -> {});
        when(repository.complete(any())).thenReturn(false);

        executor.execute(claimedJob(1, 3));

        verify(metrics).staleResultRejected();
    }

    @Test
    void releasesClaimWhenHeartbeatCannotStart() {
        when(leaseManager.manage(any(), any())).thenThrow(new IllegalStateException("scheduler unavailable"));
        ClaimedJob claimedJob = claimedJob(1, 3);

        executor.execute(claimedJob);

        verify(repository)
                .releaseClaim(claimedJob.job().id(), claimedJob.job().claimGeneration(), JobFixtures.WORKER, NOW);
        verify(repository, never()).complete(any());
    }

    @Test
    void appliesExecutionPoliciesBeforeInvokingTheHandler() {
        boolean[] policyApplied = {false};
        when(executionPolicies.orderedStream()).thenReturn(Stream.of(context -> policyApplied[0] = true));
        stubHandler(context -> assertThat(policyApplied[0]).isTrue());

        executor.execute(claimedJob(1, 3));

        assertThat(captureCompletion().nextStatus()).isEqualTo(JobStatus.COMPLETED);
    }

    @Test
    void recordsExecutionPolicyFailureWithoutInvokingTheHandler() throws Exception {
        when(executionPolicies.orderedStream()).thenReturn(Stream.of(context -> {
            throw new RetryableJobException("simulated demo failure");
        }));
        JobHandler handler = mock(JobHandler.class);
        when(handlerRegistry.require(JobType.EMAIL_NOTIFICATION)).thenReturn(handler);

        executor.execute(claimedJob(1, 3));

        JobCompletion completion = captureCompletion();
        assertThat(completion.nextStatus()).isEqualTo(JobStatus.RETRY_WAIT);
        assertThat(completion.lastError()).contains("simulated demo failure");
        verify(handler, never()).handle(any());
    }

    private void stubHandler(HandlerBody body) {
        when(handlerRegistry.require(JobType.EMAIL_NOTIFICATION)).thenReturn(new JobHandler() {
            @Override
            public JobType type() {
                return JobType.EMAIL_NOTIFICATION;
            }

            @Override
            public void handle(JobExecutionContext context) throws Exception {
                body.accept(context);
            }
        });
    }

    private ClaimedJob claimedJob(int attemptCount, int maxAttempts) {
        Job job = JobFixtures.job(
                java.util.UUID.randomUUID(),
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Welcome\"}",
                JobStatus.RUNNING,
                attemptCount,
                maxAttempts,
                NOW,
                NOW,
                null,
                null,
                JobFixtures.WORKER,
                attemptCount);
        return JobFixtures.claimed(job);
    }

    private JobCompletion captureCompletion() {
        ArgumentCaptor<JobCompletion> captor = ArgumentCaptor.forClass(JobCompletion.class);
        verify(repository).complete(captor.capture());
        return captor.getValue();
    }

    @FunctionalInterface
    private interface HandlerBody {
        void accept(JobExecutionContext context) throws Exception;
    }
}
