package com.shvmpk.retrybox.retry;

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
 * Promotes retry-wait jobs whose backoff deadline has passed back into the claimable PENDING pool.
 *
 * <p>Retry scheduling is owned by the database rather than by an in-memory timer, so a restart does
 * not lose pending retries.
 */
@Component
public class RetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(RetryScheduler.class);

    private final JobRepository repository;
    private final ScheduledThreadPoolExecutor scheduler;
    private final RetryBoxProperties.Recovery config;
    private final JobMetrics metrics;
    private final DatabaseAvailability databaseAvailability;
    private final Clock clock;

    private volatile ScheduledFuture<?> future;

    public RetryScheduler(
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
        long interval = config.retrySweepInterval().toMillis();
        future = scheduler.scheduleWithFixedDelay(this::promote, interval, interval, TimeUnit.MILLISECONDS);
        log.info("Retry promotion scheduler started interval={}", config.retrySweepInterval());
    }

    public synchronized void stop() {
        ScheduledFuture<?> current = future;
        future = null;
        if (current != null) {
            current.cancel(false);
        }
    }

    private void promote() {
        try {
            List<Job> promoted = repository.promoteDueRetries(clock.instant(), config.batchSize());
            databaseAvailability.recordSuccess();
            for (Job job : promoted) {
                metrics.retryPromoted(job.type());
                log.atDebug()
                        .addKeyValue("jobId", job.id())
                        .addKeyValue("jobType", job.type())
                        .addKeyValue("attemptNumber", job.attemptCount())
                        .log("Due retry promoted to PENDING");
            }
        } catch (DataAccessException exception) {
            databaseAvailability.recordFailure(exception);
        } catch (RuntimeException exception) {
            log.atError().log("Unexpected failure while promoting due retries", exception);
        }
    }
}
