package com.shvmpk.retrybox.execution;

/**
 * Cooperative cancellation signal. Thrown by {@link JobExecutionContext#checkCancellation()} and
 * expected from interruption-aware handlers when a cancellation request is observed.
 *
 * <p>The resulting job attempt is recorded as cancelled and the job transitions to CANCELLED. Side
 * effects performed before the signal was observed cannot be undone; handlers must remain
 * idempotent.
 */
public class JobCancelledException extends RuntimeException {

    public JobCancelledException(String message) {
        super(message);
    }

    public JobCancelledException(String message, Throwable cause) {
        super(message, cause);
    }
}
