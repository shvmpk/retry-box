package com.shvmpk.retrybox.job.domain;

public enum AttemptOutcome {
    SUCCEEDED,
    FAILED,
    ABANDONED,
    STALE,
    CANCELLED
}
