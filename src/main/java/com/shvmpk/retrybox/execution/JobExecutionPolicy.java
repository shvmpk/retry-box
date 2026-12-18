package com.shvmpk.retrybox.execution;

/**
 * Extension point invoked by {@link JobExecutor} after a job attempt starts and before its handler
 * runs.
 *
 * <p>Policies are optional. When none is registered the executor calls the handler directly, so
 * feature-specific simulation or instrumentation never has to live inside production handlers.
 */
@FunctionalInterface
public interface JobExecutionPolicy {

    void apply(JobExecutionContext context) throws InterruptedException;
}
