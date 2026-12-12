package com.shvmpk.retrybox.recovery;

/**
 * Handle to an active lease. Closing the guard stops heartbeats but deliberately does not interrupt
 * the execution thread, which allows the engine to persist the final outcome.
 */
public interface LeaseGuard extends AutoCloseable {

    boolean ownershipLost();

    boolean cancellationRequested();

    boolean deadlineExceeded();

    @Override
    void close();
}
