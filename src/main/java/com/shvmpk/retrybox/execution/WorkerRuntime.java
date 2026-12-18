package com.shvmpk.retrybox.execution;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.maintenance.RetentionScheduler;
import com.shvmpk.retrybox.observability.WorkerStatusProbe;
import com.shvmpk.retrybox.recovery.RecoveryScheduler;
import com.shvmpk.retrybox.retry.RetryScheduler;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Owns the worker runtime lifecycle.
 *
 * <p>Startup begins recovery before polling so abandoned work is visible immediately. Shutdown
 * stops claiming first, then stops recovery, retry promotion, and retention cleanup, and finally
 * drains the pool for the configured grace period. Work that cannot finish is left to lease
 * recovery rather than being silently discarded.
 */
@Component
public class WorkerRuntime implements SmartLifecycle, WorkerStatusProbe {

    private static final Logger log = LoggerFactory.getLogger(WorkerRuntime.class);

    private final JobDispatcher dispatcher;
    private final WorkerPool workerPool;
    private final WorkerState workerState;
    private final RetryBoxProperties properties;
    private final RetryBoxProperties.Worker config;
    private final ScheduledThreadPoolExecutor scheduler;
    private final RecoveryScheduler recoveryScheduler;
    private final RetryScheduler retryScheduler;
    private final RetentionScheduler retentionScheduler;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile ScheduledFuture<?> pollFuture;

    public WorkerRuntime(
            JobDispatcher dispatcher,
            WorkerPool workerPool,
            WorkerState workerState,
            RetryBoxProperties properties,
            ScheduledThreadPoolExecutor scheduler,
            RecoveryScheduler recoveryScheduler,
            RetryScheduler retryScheduler,
            RetentionScheduler retentionScheduler) {
        this.dispatcher = dispatcher;
        this.workerPool = workerPool;
        this.workerState = workerState;
        this.properties = properties;
        this.config = properties.worker();
        this.scheduler = scheduler;
        this.recoveryScheduler = recoveryScheduler;
        this.retryScheduler = retryScheduler;
        this.retentionScheduler = retentionScheduler;
    }

    @Override
    public synchronized void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        if (!config.enabled()) {
            log.info("Worker runtime is disabled; API and recovery endpoints remain available");
            return;
        }

        workerState.start();
        recoveryScheduler.start();
        retryScheduler.start();
        retentionScheduler.start();
        if (!properties.messaging().enabled()) {
            pollFuture = scheduler.scheduleWithFixedDelay(
                    this::pollSafely, 0, config.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
            log.info(
                    "Worker runtime started in database-polling mode concurrency={} queueCapacity={} pollInterval={} leaseDuration={} heartbeatInterval={}",
                    config.concurrency(),
                    config.queueCapacity(),
                    config.pollInterval(),
                    config.leaseDuration(),
                    config.heartbeatInterval());
        } else {
            log.info(
                    "Worker runtime started in messaging mode concurrency={} queueCapacity={} leaseDuration={} heartbeatInterval={}",
                    config.concurrency(),
                    config.queueCapacity(),
                    config.leaseDuration(),
                    config.heartbeatInterval());
        }
    }

    @Override
    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }

        workerState.beginStopping();
        ScheduledFuture<?> current = pollFuture;
        pollFuture = null;
        if (current != null) {
            current.cancel(false);
        }
        retentionScheduler.stop();
        retryScheduler.stop();
        recoveryScheduler.stop();

        if (!config.enabled()) {
            log.info("Worker runtime stopped");
            return;
        }

        log.info("Worker runtime draining for up to {}", config.shutdownGrace());
        workerPool.shutdownGracefully();
        log.info("Worker runtime stopped");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isWorkerRunning() {
        return config.enabled() && running.get();
    }

    @Override
    public boolean isAcceptingWork() {
        return config.enabled() && workerState.isAcceptingWork();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        // Start after infrastructure beans and stop before the web server stops accepting requests.
        return Integer.MAX_VALUE - 100;
    }

    private void pollSafely() {
        try {
            dispatcher.dispatchAvailable();
        } catch (RuntimeException exception) {
            log.atError().log("Unexpected failure in the job polling cycle", exception);
        }
    }
}
