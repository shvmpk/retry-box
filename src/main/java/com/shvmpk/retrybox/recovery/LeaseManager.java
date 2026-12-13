package com.shvmpk.retrybox.recovery;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobMetrics;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.LeaseRenewal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Renews execution leases and delivers cooperative signals to the executing handler.
 *
 * <p>The heartbeat thread never mutates terminal job state. It only extends the lease, observes
 * cancellation requests, detects fencing, and interrupts the handler when a signal needs to be
 * delivered. The executing thread remains responsible for recording the outcome, which is guarded
 * by the claim generation in the database.
 */
@Component
public class LeaseManager {

    private static final Logger log = LoggerFactory.getLogger(LeaseManager.class);

    private final JobRepository repository;
    private final ScheduledThreadPoolExecutor scheduler;
    private final RetryBoxProperties.Worker config;
    private final JobMetrics metrics;
    private final Clock clock;

    public LeaseManager(
            JobRepository repository,
            ScheduledThreadPoolExecutor scheduler,
            RetryBoxProperties properties,
            JobMetrics metrics,
            Clock clock) {
        this.repository = repository;
        this.scheduler = scheduler;
        this.config = properties.worker();
        this.metrics = metrics;
        this.clock = clock;
    }

    public LeaseGuard manage(ClaimedJob claimedJob, Thread executionThread) {
        Heartbeat heartbeat = new Heartbeat(claimedJob.job(), executionThread);
        heartbeat.start();
        return heartbeat;
    }

    private final class Heartbeat implements LeaseGuard {

        private final Job job;
        private final Thread executionThread;
        private final String workerId;
        private final Instant startedAt;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicBoolean cancellationRequested = new AtomicBoolean(false);
        private final AtomicBoolean ownershipLost = new AtomicBoolean(false);
        private final AtomicBoolean deadlineExceeded = new AtomicBoolean(false);
        private final AtomicBoolean interruptionDelivered = new AtomicBoolean(false);

        private volatile ScheduledFuture<?> future;

        private Heartbeat(Job job, Thread executionThread) {
            this.job = job;
            this.executionThread = executionThread;
            this.workerId = job.lockedBy();
            this.startedAt = clock.instant();
        }

        private void start() {
            long intervalMillis = config.heartbeatInterval().toMillis();
            this.future = scheduler.scheduleWithFixedDelay(
                    this::renew, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
        }

        private void renew() {
            if (closed.get()) {
                return;
            }

            Instant now = clock.instant();
            if (Duration.between(startedAt, now).compareTo(config.maxExecutionTime()) >= 0) {
                if (deadlineExceeded.compareAndSet(false, true)) {
                    metrics.executionDeadlineExceeded();
                    log.atWarn()
                            .addKeyValue("jobId", job.id())
                            .addKeyValue("workerId", workerId)
                            .addKeyValue("attemptNumber", job.attemptCount())
                            .log("Execution deadline exceeded; stopping lease renewal and interrupting handler");
                }
                interruptOnce();
                cancelHeartbeat();
                return;
            }

            try {
                LeaseRenewal renewal = repository.renewLease(
                        job.id(), job.claimGeneration(), workerId, now.plus(config.leaseDuration()), now);

                if (!renewal.renewed()) {
                    if (ownershipLost.compareAndSet(false, true)) {
                        metrics.leaseLost();
                        log.atWarn()
                                .addKeyValue("jobId", job.id())
                                .addKeyValue("workerId", workerId)
                                .addKeyValue("claimGeneration", job.claimGeneration())
                                .log("Lease renewal was fenced; another worker owns the job");
                    }
                    interruptOnce();
                    cancelHeartbeat();
                    return;
                }

                if (renewal.cancellationRequested() && cancellationRequested.compareAndSet(false, true)) {
                    log.atInfo()
                            .addKeyValue("jobId", job.id())
                            .addKeyValue("workerId", workerId)
                            .log("Cancellation requested; interrupting handler for cooperative shutdown");
                    interruptOnce();
                }
            } catch (RuntimeException exception) {
                // Ownership is not declared lost on a transient database failure. The completion
                // update remains fenced, and the recovery sweeper will reconcile the lease if the
                // outage outlasts it.
                log.atError()
                        .addKeyValue("jobId", job.id())
                        .addKeyValue("workerId", workerId)
                        .log("Lease renewal failed", exception);
            }
        }

        private void interruptOnce() {
            if (interruptionDelivered.compareAndSet(false, true) && executionThread.isAlive()) {
                executionThread.interrupt();
            }
        }

        private void cancelHeartbeat() {
            ScheduledFuture<?> current = future;
            if (current != null) {
                current.cancel(false);
            }
        }

        @Override
        public boolean ownershipLost() {
            return ownershipLost.get();
        }

        @Override
        public boolean cancellationRequested() {
            return cancellationRequested.get();
        }

        @Override
        public boolean deadlineExceeded() {
            return deadlineExceeded.get();
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                cancelHeartbeat();
            }
        }
    }
}
