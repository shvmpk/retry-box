package com.shvmpk.retrybox.execution;

import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.retry.PermanentJobException;

/**
 * Raised when no handler covers a claimed job. A missing handler cannot be fixed by another
 * attempt, so it is modelled as a permanent failure.
 */
public class JobHandlerNotFoundException extends PermanentJobException {

    public JobHandlerNotFoundException(JobType type) {
        super("No handler is registered for job type " + type);
    }
}
