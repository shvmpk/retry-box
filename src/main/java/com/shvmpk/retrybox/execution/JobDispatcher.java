package com.shvmpk.retrybox.execution;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.config.WorkerIdentity;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobMetrics;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.observability.DatabaseAvailability;
import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Claims due jobs from PostgreSQL and hands them to the bounded worker pool.
 *
 * <p>The semaphore enforces the in-process concurrency limit and prevents the dispatcher from
 * claiming more work than the pool can start immediately. Claiming is always a short, atomic
 * database transaction using {@code FOR UPDATE SKIP LOCKED}; execution happens outside that
 * transaction.
 */
@Component
public class JobDispatcher {

    private static final Logger log = LoggerFactory.getLogger(JobDispatcher.class);

    private final JobRepository repository;
    private final JobExecutor executor;
    private final WorkerPool workerPool;
    private final WorkerState workerState;
    private final WorkerIdentity workerIdentity;
    private final RetryBoxProperties.Worker config;
    private final JobMetrics metrics;
    private final DatabaseAvailability databaseAvailability;
    private final Clock clock;
    private final Semaphore executionPermits;

    public JobDispatcher(
            JobRepository repository,
            JobExecutor executor,
            WorkerPool workerPool,
            WorkerState workerState,
            WorkerIdentity workerIdentity,
            RetryBoxProperties properties,
            JobMetrics metrics,
            DatabaseAvailability databaseAvailability,
            Clock clock) {
        this.repository = repository;
        this.executor = executor;
        this.workerPool = workerPool;
        this.workerState = workerState;
        this.workerIdentity = workerIdentity;
        this.config = properties.worker();
        this.metrics = metrics;
        this.databaseAvailability = databaseAvailability;
        this.clock = clock;
        this.executionPermits = new Semaphore(config.concurrency());
    }

    /**
     * Claims and submits as many jobs as there are free execution permits.
     *
     * @return the number of jobs successfully handed to the pool
     */
    public int dispatchAvailable() {
        if (!workerState.isAcceptingWork()) {
            return 0;
        }

        int available = executionPermits.availablePermits();
        int dispatched = 0;
        for (int index = 0; index < available; index++) {
            if (!workerState.isAcceptingWork() || !executionPermits.tryAcquire()) {
                break;
            }

            ClaimedJob claimedJob;
            try {
                Optional<ClaimedJob> candidate =
                        repository.claimNext(clock.instant(), workerIdentity.workerId(), config.leaseDuration());
                databaseAvailability.recordSuccess();
                if (candidate.isEmpty()) {
                    executionPermits.release();
                    break;
                }
                claimedJob = candidate.get();
            } catch (DataAccessException exception) {
                executionPermits.release();
                databaseAvailability.recordFailure(exception);
                break;
            } catch (RuntimeException exception) {
                executionPermits.release();
                log.atError().log("Unexpected failure while claiming a job", exception);
                break;
            }

            boolean submitted = workerPool.submit(() -> {
                try {
                    executor.execute(claimedJob);
                } finally {
                    executionPermits.release();
                }
            });

            if (!submitted) {
                executionPermits.release();
                metrics.claimRejected();
                log.atWarn()
                        .addKeyValue("jobId", claimedJob.job().id())
                        .log("Worker pool rejected the execution; releasing the claim");
                releaseClaim(claimedJob);
                break;
            }

            metrics.jobClaimed(claimedJob.job().type());
            dispatched++;
            log.atDebug()
                    .addKeyValue("jobId", claimedJob.job().id())
                    .addKeyValue("jobType", claimedJob.job().type())
                    .addKeyValue("attemptNumber", claimedJob.attemptNumber())
                    .addKeyValue("workerId", workerIdentity.workerId())
                    .log("Job claimed and submitted to worker pool");
        }

        return dispatched;
    }

    private void releaseClaim(ClaimedJob claimedJob) {
        try {
            repository.releaseClaim(
                    claimedJob.job().id(),
                    claimedJob.job().claimGeneration(),
                    claimedJob.job().lockedBy(),
                    clock.instant());
        } catch (RuntimeException exception) {
            log.atWarn()
                    .addKeyValue("jobId", claimedJob.job().id())
                    .log("Unable to release rejected claim; lease recovery will reclaim it", exception);
        }
    }
}
