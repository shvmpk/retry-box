package com.shvmpk.retrybox.job.domain;

public enum JobEventType {
    SUBMITTED,
    CLAIMED,
    CLAIM_RELEASED,
    COMPLETED,
    RETRY_SCHEDULED,
    RETRY_PROMOTED,
    DEAD,
    CANCELLED,
    CANCEL_REQUESTED,
    MANUAL_RETRY,
    LEASE_EXPIRED,
    STALE_RESULT_REJECTED
}
