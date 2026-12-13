package com.shvmpk.retrybox.execution;

import com.shvmpk.retrybox.job.domain.JobType;

/**
 * Contract implemented by application code that performs the work behind a job.
 *
 * <p>RetryBox guarantees at-least-once execution attempts. A handler may therefore be invoked more
 * than once for the same job, for example when a worker dies after performing an external side
 * effect but before recording the result. Handlers must be idempotent and should use {@link
 * JobExecutionContext#jobId()} as their idempotency key when calling external systems.
 *
 * <p>Handlers should check {@link JobExecutionContext#checkCancellation()} between significant
 * steps and must preserve interruption status when catching {@link InterruptedException}.
 */
public interface JobHandler {

    JobType type();

    void handle(JobExecutionContext context) throws Exception;
}
