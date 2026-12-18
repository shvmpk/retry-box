package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.observability.SystemStatus;
import java.time.Instant;

public record SystemStatusResponse(
        Instant generatedAt,
        boolean demoMode,
        SystemStatus.DependencyStatus database,
        OutboxResponse outbox,
        BrokerResponse broker,
        WorkerResponse worker) {

    public static SystemStatusResponse from(SystemStatus status) {
        return new SystemStatusResponse(
                status.generatedAt(),
                status.demoMode(),
                status.database(),
                new OutboxResponse(
                        status.outbox().available(),
                        status.outbox().pending(),
                        status.outbox().oldestPendingAgeSeconds()),
                new BrokerResponse(
                        status.broker().enabled(),
                        status.broker().status(),
                        status.broker().readyQueueDepth(),
                        status.broker().consumers(),
                        status.broker().deadLetterDepth()),
                new WorkerResponse(
                        status.worker().enabled(),
                        status.worker().mode(),
                        status.worker().running(),
                        status.worker().acceptingWork(),
                        status.worker().workerId()));
    }

    public record OutboxResponse(boolean available, Long pending, Long oldestPendingAgeSeconds) {}

    public record BrokerResponse(
            boolean enabled,
            SystemStatus.BrokerHealthStatus status,
            Long readyQueueDepth,
            Integer consumers,
            Long deadLetterDepth) {}

    public record WorkerResponse(
            boolean enabled, SystemStatus.WorkerMode mode, boolean running, boolean acceptingWork, String workerId) {}
}
