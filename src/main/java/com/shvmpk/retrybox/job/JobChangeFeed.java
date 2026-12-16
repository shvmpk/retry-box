package com.shvmpk.retrybox.job;

import java.util.function.Consumer;

/**
 * Push source for job lifecycle changes. Implementations may drop notifications while a
 * subscriber is disconnected; callers are expected to provide a polling or reconciliation path.
 */
public interface JobChangeFeed extends AutoCloseable {

    void subscribe(Consumer<JobChange> listener);

    @Override
    void close();
}
