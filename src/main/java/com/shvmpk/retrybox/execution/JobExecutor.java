package com.shvmpk.retrybox.execution;

import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobMetrics;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobCompletion;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.recovery.LeaseGuard;
import com.shvmpk.retrybox.recovery.LeaseManager;
import com.shvmpk.retrybox.retry.FailureClassifier;
import com.shvmpk.retrybox.retry.FailureType;
import com.shvmpk.retrybox.retry.RetryPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Executes one claimed attempt and records its outcome.
 *
 * <p>The database transaction used to claim the job has already committed before this class runs.
 * No database transaction is held while the handler executes, which is essential for throughput and
 * for keeping row locks short-lived.
 */
@Component
public class JobExecutor {

    private static final Logger log = LoggerFactory.getLogger(JobExecutor.class);
    private static final int MAX_ERROR_TYPE_LENGTH = 255;
    private static final int MAX_ERROR_MESSAGE_LENGTH = 4096;

    private final JobRepository repository;
    private final JobHandlerRegistry handlerRegistry;
    private final FailureClassifier failureClassifier;
    private final RetryPolicy retryPolicy;
    private final LeaseManager leaseManager;
    private final WorkerState workerState;
    private final JobMetrics metrics;
    private final JsonCodec jsonCodec;
    private final ObjectProvider<JobExecutionPolicy> executionPolicies;
    private final Clock clock;

    public JobExecutor(
            JobRepository repository,
            JobHandlerRegistry handlerRegistry,
            FailureClassifier failureClassifier,
            RetryPolicy retryPolicy,
            LeaseManager leaseManager,
            WorkerState workerState,
            JobMetrics metrics,
            JsonCodec jsonCodec,
            ObjectProvider<JobExecutionPolicy> executionPolicies,
            Clock clock) {
        this.repository = repository;
        this.handlerRegistry = handlerRegistry;
        this.failureClassifier = failureClassifier;
        this.retryPolicy = retryPolicy;
        this.leaseManager = leaseManager;
        this.workerState = workerState;
        this.metrics = metrics;
        this.jsonCodec = jsonCodec;
        this.executionPolicies = executionPolicies;
        this.clock = clock;
    }

    public boolean execute(ClaimedJob claimedJob) {
        Job job = claimedJob.job();
        String workerId = job.lockedBy();

        MDC.put("jobId", job.id().toString());
        MDC.put("tenantId", job.tenantId());
        MDC.put("attemptNumber", Integer.toString(claimedJob.attemptNumber()));
        MDC.put("workerId", workerId == null ? "" : workerId);

        try {
            // A worker thread may be reused after an interrupted execution. Clear any stale flag
            // before handing the thread to application code.
            Thread.interrupted();

            LeaseGuard lease;
            try {
                lease = leaseManager.manage(claimedJob, Thread.currentThread());
            } catch (RuntimeException exception) {
                log.atError()
                        .addKeyValue("jobId", job.id())
                        .addKeyValue("workerId", workerId)
                        .log("Unable to start lease heartbeat; releasing claim", exception);
                return releaseAfterFailedStart(claimedJob);
            }

            long startedNanos = System.nanoTime();
            boolean succeeded = false;
            boolean shutdownInterrupted = false;
            Throwable failure = null;

            try {
                if (job.isCancellationRequested()) {
                    throw new JobCancelledException("Cancellation was requested before execution started");
                }

                JsonNode payload = jsonCodec.readTree(job.payload());
                JobExecutionContext context = new JobExecutionContext(
                        job,
                        claimedJob.attemptId(),
                        claimedJob.attemptNumber(),
                        workerId,
                        payload,
                        lease::cancellationRequested);

                log.atInfo()
                        .addKeyValue("jobId", job.id())
                        .addKeyValue("jobType", job.type())
                        .addKeyValue("attemptNumber", claimedJob.attemptNumber())
                        .addKeyValue("maxAttempts", job.maxAttempts())
                        .addKeyValue("workerId", workerId)
                        .log("Job execution started");

                JobHandler handler = handlerRegistry.require(job.type());
                for (JobExecutionPolicy policy :
                        executionPolicies.orderedStream().toList()) {
                    policy.apply(context);
                }
                handler.handle(context);
                succeeded = true;
            } catch (JobCancelledException exception) {
                failure = exception;
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                failure = exception;
                shutdownInterrupted = workerState.isStopping();
            } catch (Exception exception) {
                failure = exception;
            } finally {
                lease.close();
            }

            Instant completedAt = clock.instant();
            Duration duration = Duration.ofNanos(System.nanoTime() - startedNanos);
            // Clear the flag restored above so it cannot leak into the next task on this thread
            // or interfere with the JDBC calls that persist the outcome.
            Thread.interrupted();

            if (shutdownInterrupted) {
                return abandonOnShutdown(claimedJob, duration);
            }

            CompletedAttempt outcome = resolveOutcome(claimedJob, succeeded, failure, lease, completedAt, duration);
            boolean recorded = persistOutcome(claimedJob, outcome, completedAt);

            log.atLevel(outcome.status() == JobStatus.DEAD ? Level.WARN : Level.INFO)
                    .addKeyValue("jobId", job.id())
                    .addKeyValue("jobType", job.type())
                    .addKeyValue("attemptNumber", claimedJob.attemptNumber())
                    .addKeyValue("workerId", workerId)
                    .addKeyValue("status", outcome.status())
                    .addKeyValue("durationMs", duration.toMillis())
                    .addKeyValue("nextExecutionAt", outcome.nextExecutionAt())
                    .log(outcome.logMessage());
            return recorded;
        } finally {
            Thread.interrupted();
            MDC.clear();
        }
    }

    private CompletedAttempt resolveOutcome(
            ClaimedJob claimedJob,
            boolean succeeded,
            Throwable failure,
            LeaseGuard lease,
            Instant completedAt,
            Duration duration) {
        Job job = claimedJob.job();

        if (succeeded) {
            return new CompletedAttempt(
                    JobStatus.COMPLETED,
                    AttemptOutcome.SUCCEEDED,
                    completedAt,
                    null,
                    null,
                    null,
                    null,
                    duration,
                    "Job completed");
        }

        if (failure instanceof JobCancelledException || lease.cancellationRequested()) {
            String errorType =
                    failure == null ? "CANCELLED" : failure.getClass().getSimpleName();
            String errorMessage = failure == null ? "Cancellation requested" : messageOf(failure);
            return new CompletedAttempt(
                    JobStatus.CANCELLED,
                    AttemptOutcome.CANCELLED,
                    completedAt,
                    null,
                    null,
                    truncate(errorType, MAX_ERROR_TYPE_LENGTH),
                    truncate(errorMessage, MAX_ERROR_MESSAGE_LENGTH),
                    duration,
                    "Job cancelled");
        }

        if (failure == null) {
            failure = new IllegalStateException("Job execution finished without a result");
        }

        String errorType = truncate(failure.getClass().getSimpleName(), MAX_ERROR_TYPE_LENGTH);
        String errorMessage = truncate(messageOf(failure), MAX_ERROR_MESSAGE_LENGTH);
        String lastError = truncate(errorType + ": " + errorMessage, MAX_ERROR_MESSAGE_LENGTH);

        FailureType classification = failureClassifier.classify(failure);
        if (classification == FailureType.PERMANENT || claimedJob.attemptNumber() >= job.maxAttempts()) {
            return new CompletedAttempt(
                    JobStatus.DEAD,
                    AttemptOutcome.FAILED,
                    completedAt,
                    null,
                    lastError,
                    errorType,
                    errorMessage,
                    duration,
                    "Job moved to DEAD after a non-retryable failure or exhausted attempts");
        }

        Duration delay = retryPolicy.delayForAttempt(job.type(), claimedJob.attemptNumber());
        Instant nextExecutionAt = completedAt.plus(delay);
        return new CompletedAttempt(
                JobStatus.RETRY_WAIT,
                AttemptOutcome.FAILED,
                completedAt,
                nextExecutionAt,
                lastError,
                errorType,
                errorMessage,
                duration,
                "Transient failure; job scheduled for retry");
    }

    private boolean persistOutcome(ClaimedJob claimedJob, CompletedAttempt outcome, Instant now) {
        JobCompletion completion = new JobCompletion(
                claimedJob.job().id(),
                claimedJob.job().claimGeneration(),
                claimedJob.job().lockedBy(),
                claimedJob.attemptId(),
                outcome.status(),
                outcome.completedAt(),
                outcome.nextExecutionAt(),
                outcome.lastError(),
                outcome.errorType(),
                outcome.errorMessage(),
                outcome.attemptOutcome(),
                outcome.duration(),
                now);
        try {
            boolean applied = repository.complete(completion);
            if (!applied) {
                metrics.staleResultRejected();
                log.atWarn()
                        .addKeyValue("jobId", claimedJob.job().id())
                        .addKeyValue("claimGeneration", claimedJob.job().claimGeneration())
                        .addKeyValue("workerId", claimedJob.job().lockedBy())
                        .log("Result rejected because the claim is no longer owned by this worker");
                return true;
            }
            metrics.attemptFinished(
                    claimedJob.job().type(), outcome.status(), outcome.attemptOutcome(), outcome.duration());
            return true;
        } catch (DataAccessException exception) {
            // The job remains RUNNING and the lease stops being renewed. Recovery will requeue it
            // after expiry; the handler must tolerate a duplicate attempt.
            log.atError()
                    .addKeyValue("jobId", claimedJob.job().id())
                    .addKeyValue("workerId", claimedJob.job().lockedBy())
                    .log("Unable to persist job outcome; lease recovery will reconcile the job", exception);
            return false;
        }
    }

    private boolean abandonOnShutdown(ClaimedJob claimedJob, Duration duration) {
        Job job = claimedJob.job();
        try {
            var released = repository.releaseClaim(job.id(), job.claimGeneration(), job.lockedBy(), clock.instant());
            if (released.isPresent()) {
                metrics.attemptFinished(job.type(), JobStatus.PENDING, AttemptOutcome.ABANDONED, duration);
                log.atInfo()
                        .addKeyValue("jobId", job.id())
                        .addKeyValue("workerId", job.lockedBy())
                        .addKeyValue("durationMs", duration.toMillis())
                        .log("Job released during graceful shutdown; it will be claimed again after restart");
                return true;
            }
            log.atWarn()
                    .addKeyValue("jobId", job.id())
                    .addKeyValue("workerId", job.lockedBy())
                    .log("Unable to release job during shutdown; lease recovery will reclaim it");
            return false;
        } catch (RuntimeException exception) {
            log.atWarn()
                    .addKeyValue("jobId", job.id())
                    .addKeyValue("workerId", job.lockedBy())
                    .log("Unable to release job during shutdown; lease recovery will reclaim it", exception);
            return false;
        }
    }

    private boolean releaseAfterFailedStart(ClaimedJob claimedJob) {
        Job job = claimedJob.job();
        try {
            return repository
                    .releaseClaim(job.id(), job.claimGeneration(), job.lockedBy(), clock.instant())
                    .isPresent();
        } catch (RuntimeException exception) {
            log.atWarn()
                    .addKeyValue("jobId", job.id())
                    .log("Unable to release claim after heartbeat failure", exception);
            return false;
        }
    }

    private static String messageOf(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength - 3) + "...";
    }

    private record CompletedAttempt(
            JobStatus status,
            AttemptOutcome attemptOutcome,
            Instant completedAt,
            Instant nextExecutionAt,
            String lastError,
            String errorType,
            String errorMessage,
            Duration duration,
            String logMessage) {}
}
