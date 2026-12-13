package com.shvmpk.retrybox.job.domain;

public enum JobStatus {
    PENDING,
    RUNNING,
    RETRY_WAIT,
    COMPLETED,
    DEAD,
    CANCELLED;

    public boolean isTerminal() {
        return this == COMPLETED || this == DEAD || this == CANCELLED;
    }

    public boolean isActive() {
        return this == PENDING || this == RUNNING || this == RETRY_WAIT;
    }
}
