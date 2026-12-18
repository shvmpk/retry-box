package com.shvmpk.retrybox.maintenance;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Deletes aged, no-longer-needed history in bounded batches.
 *
 * <p>Unpublished outbox rows are never touched because they are durable delivery intents. Job
 * events are pruned only for terminal jobs, so active jobs keep their full timeline. Each batch is
 * a separate statement and locks rows with {@code SKIP LOCKED}, allowing multiple workers to run
 * cleanup concurrently without long lock waits.
 */
@Component
public class RetentionScheduler {

    private static final Logger log = LoggerFactory.getLogger(RetentionScheduler.class);

    private final RetentionRepository repository;
    private final ScheduledThreadPoolExecutor scheduler;
    private final RetryBoxProperties.Retention config;
    private final Clock clock;

    private volatile ScheduledFuture<?> future;

    public RetentionScheduler(
            RetentionRepository repository,
            ScheduledThreadPoolExecutor scheduler,
            RetryBoxProperties properties,
            Clock clock) {
        this.repository = repository;
        this.scheduler = scheduler;
        this.config = properties.retention();
        this.clock = clock;
    }

    public synchronized void start() {
        if (!config.enabled()) {
            log.info("Retention cleanup is disabled");
            return;
        }
        if (future != null && !future.isCancelled()) {
            return;
        }
        long interval = config.sweepInterval().toMillis();
        future = scheduler.scheduleWithFixedDelay(this::sweepSafely, interval, interval, TimeUnit.MILLISECONDS);
        log.info(
                "Retention cleanup scheduler started interval={} outboxPublishedAge={} terminalEventAge={} batchSize={}",
                config.sweepInterval(),
                config.outboxPublishedAge(),
                config.terminalEventAge(),
                config.batchSize());
    }

    public synchronized void stop() {
        ScheduledFuture<?> current = future;
        future = null;
        if (current != null) {
            current.cancel(false);
        }
    }

    private void sweepSafely() {
        try {
            sweep();
        } catch (RuntimeException exception) {
            log.atError().log("Unexpected failure in retention cleanup", exception);
        }
    }

    void sweep() {
        if (!config.enabled()) {
            return;
        }
        Instant now = clock.instant();
        long outboxDeleted = deleteBatches(
                "outbox_events", now.minus(config.outboxPublishedAge()), repository::deletePublishedOutboxBefore);
        long eventsDeleted = deleteBatches(
                "job_events", now.minus(config.terminalEventAge()), repository::deleteTerminalJobEventsBefore);
        if (outboxDeleted > 0 || eventsDeleted > 0) {
            log.atInfo()
                    .addKeyValue("outboxDeleted", outboxDeleted)
                    .addKeyValue("jobEventsDeleted", eventsDeleted)
                    .log("Retention cleanup removed aged rows");
        }
    }

    private long deleteBatches(String table, Instant cutoff, BatchDeleter deleter) {
        long total = 0;
        for (int batch = 0; batch < config.maxBatchesPerRun(); batch++) {
            int deleted;
            try {
                deleted = deleter.delete(cutoff, config.batchSize());
            } catch (DataAccessException exception) {
                log.atWarn()
                        .addKeyValue("table", table)
                        .addKeyValue("deletedBeforeFailure", total)
                        .log("Retention cleanup stopped after a database failure", exception);
                break;
            } catch (RuntimeException exception) {
                log.atError()
                        .addKeyValue("table", table)
                        .addKeyValue("deletedBeforeFailure", total)
                        .log("Retention cleanup stopped after an unexpected failure", exception);
                break;
            }
            if (deleted <= 0) {
                break;
            }
            total += deleted;
            if (deleted < config.batchSize()) {
                break;
            }
        }
        return total;
    }

    @FunctionalInterface
    private interface BatchDeleter {
        int delete(Instant cutoff, int batchSize);
    }
}
