package com.shvmpk.retrybox.outbox;

import com.shvmpk.retrybox.platform.JsonCodec;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Factory for the outbox events that notify workers that a job is ready to be claimed. */
public final class OutboxEvents {

    public static final String AGGREGATE_JOB = "JOB";
    public static final String JOB_READY = "JOB_READY";

    private OutboxEvents() {}

    public static OutboxEvent jobReady(
            UUID jobId,
            String jobType,
            String tenantId,
            Instant availableAt,
            Instant now,
            String reason,
            JsonCodec jsonCodec) {
        String payload = jsonCodec.write(Map.of(
                "jobId", jobId.toString(),
                "jobType", jobType,
                "tenantId", tenantId,
                "reason", reason));
        return new OutboxEvent(
                UUID.randomUUID(),
                AGGREGATE_JOB,
                jobId,
                JOB_READY,
                payload,
                availableAt,
                now,
                null,
                0,
                availableAt,
                null);
    }
}
