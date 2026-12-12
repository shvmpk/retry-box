package com.shvmpk.retrybox.job;

public enum AttemptOutcome {
    SUCCEEDED,
    FAILED,
    ABANDONED,
    STALE,
    CANCELLED
}
