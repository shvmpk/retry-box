package com.shvmpk.retrybox.execution;

import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobType;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import tools.jackson.databind.JsonNode;

/**
 * Immutable view of a claimed job supplied to a handler.
 *
 * <p>The snapshot is taken at claim time. The authoritative job record remains in PostgreSQL and is
 * updated by the engine after the handler returns; handlers must not attempt to mutate job state
 * themselves.
 */
public final class JobExecutionContext {

    private final Job job;
    private final UUID attemptId;
    private final int attemptNumber;
    private final String workerId;
    private final JsonNode payload;
    private final BooleanSupplier cancellationRequested;

    public JobExecutionContext(
            Job job,
            UUID attemptId,
            int attemptNumber,
            String workerId,
            JsonNode payload,
            BooleanSupplier cancellationRequested) {
        this.job = job;
        this.attemptId = attemptId;
        this.attemptNumber = attemptNumber;
        this.workerId = workerId;
        this.payload = payload;
        this.cancellationRequested = cancellationRequested;
    }

    public UUID jobId() {
        return job.id();
    }

    public String tenantId() {
        return job.tenantId();
    }

    public JobType jobType() {
        return job.type();
    }

    public int attemptNumber() {
        return attemptNumber;
    }

    public int maxAttempts() {
        return job.maxAttempts();
    }

    public UUID attemptId() {
        return attemptId;
    }

    public String workerId() {
        return workerId;
    }

    public JsonNode payload() {
        return payload;
    }

    public int payloadSchemaVersion() {
        return job.payloadSchemaVersion();
    }

    public boolean isCancellationRequested() {
        return cancellationRequested.getAsBoolean();
    }

    /**
     * Aborts the handler when a cancellation request has been observed. Handlers should call this
     * between significant steps, particularly before performing an external side effect.
     */
    public void checkCancellation() {
        if (isCancellationRequested()) {
            throw new JobCancelledException("Cancellation was requested for job " + job.id());
        }
    }
}
