package com.shvmpk.retrybox.messaging;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Drives the outbox publisher on every runtime role. API-only instances must publish accepted
 * jobs, and worker instances must publish retry and recovery notifications.
 */
@Component
@ConditionalOnProperty(prefix = "retrybox.messaging", name = "enabled", havingValue = "true")
public class OutboxPublisherRuntime implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisherRuntime.class);

    private final OutboxPublisher publisher;
    private final ScheduledThreadPoolExecutor scheduler;
    private final RetryBoxProperties.Messaging config;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile ScheduledFuture<?> future;

    public OutboxPublisherRuntime(
            OutboxPublisher publisher, ScheduledThreadPoolExecutor scheduler, RetryBoxProperties properties) {
        this.publisher = publisher;
        this.scheduler = scheduler;
        this.config = properties.messaging();
    }

    @Override
    public synchronized void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        future = scheduler.scheduleWithFixedDelay(
                publisher::publishSafely, 0, config.outboxPollInterval().toMillis(), TimeUnit.MILLISECONDS);
        log.info(
                "Outbox publisher started interval={} batchSize={}",
                config.outboxPollInterval(),
                config.publisherBatchSize());
    }

    @Override
    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        ScheduledFuture<?> current = future;
        future = null;
        if (current != null) {
            current.cancel(false);
        }
        log.info("Outbox publisher stopped");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 200;
    }
}
