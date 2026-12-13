package com.shvmpk.retrybox.recovery;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobMetrics;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.observability.DatabaseAvailability;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Reclaims jobs whose worker stopped renewing its lease.
 *
 * <p>A lease expiry does not prove that the old handler stopped executing. Recovery therefore
 * increments the claim generation, invalidating every future update from the previous owner. Any
 * observable external side effect from the old attempt must be handled by the handler's idempotency
 * contract.
 */
@Component
public class RecoveryScheduler {

    private static final Logger log = LoggerFactory.getLogger(RecoveryScheduler.class);

    private final JobRepository repository;
    private final ScheduledThreadPoolExecutor scheduler;
    private final RetryBoxProperties.Recovery config;
    private final JobMetrics metrics;
    private final DatabaseAvailability databaseAvailability;
    private final Clock clock;

    private volatile ScheduledFuture<?> future;

    public RecoveryScheduler(
            JobRepository repository,
            ScheduledThreadPoolExecutor scheduler,
            RetryBoxProperties properties,
            JobMetrics metrics,
            DatabaseAvailability databaseAvailability,
            Clock clock) {
        this.repository = repository;
        this.scheduler = scheduler;
        this.config = properties.recovery();
        this.metrics = metrics;
        this.databaseAvailability = databaseAvailability;
        this.clock = clock;
    }

    public synchronized void start() {
        if (future != null && !future.isCancelled()) {
            return;
        }
        long interval = config.sweepInterval().toMillis();
        future = scheduler.scheduleWithFixedDelay(this::sweep, interval, interval, TimeUnit.MILLISECONDS);
        log.info("Lease recovery scheduler started interval={}", config.sweepInterval());
    }

    public synchronized void stop() {
        ScheduledFuture<?> current = future;
        future = null;
        if (current != null) {
            current.cancel(false);
        }
    }

    private void sweep() {
        try {
            List<Job> recovered = repository.recoverExpiredLeases(clock.instant(), config.batchSize());
            databaseAvailability.recordSuccess();
            for (Job job : recovered) {
                metrics.leaseExpired(job.status());
                log.atWarn()
                        .addKeyValue("jobId", job.id())
                        .addKeyValue("jobType", job.type())
                        .addKeyValue("attemptNumber", job.attemptCount())
                        .addKeyValue("nextStatus", job.status())
                        .log("Recovered job with an expired lease");
            }
        } catch (DataAccessException exception) {
            databaseAvailability.recordFailure(exception);
        } catch (RuntimeException exception) {
            log.atError().log("Unexpected failure while recovering expired leases", exception);
        }
    }
}
