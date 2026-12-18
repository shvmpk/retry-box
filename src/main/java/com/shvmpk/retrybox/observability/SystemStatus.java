package com.shvmpk.retrybox.observability;

import java.time.Instant;

public record SystemStatus(
        Instant generatedAt,
        boolean demoMode,
        DependencyStatus database,
        OutboxStatus outbox,
        BrokerStatus broker,
        WorkerStatus worker) {

    public enum DependencyStatus {
        UP,
        DOWN
    }

    public enum BrokerHealthStatus {
        UP,
        DOWN,
        DISABLED
    }

    public enum WorkerMode {
        MESSAGING,
        POLLING,
        DISABLED
    }

    public record OutboxStatus(boolean available, Long pending, Long oldestPendingAgeSeconds) {}

    public record BrokerStatus(
            boolean enabled,
            BrokerHealthStatus status,
            Long readyQueueDepth,
            Integer consumers,
            Long deadLetterDepth) {}

    public record WorkerStatus(
            boolean enabled, WorkerMode mode, boolean running, boolean acceptingWork, String workerId) {}
}
