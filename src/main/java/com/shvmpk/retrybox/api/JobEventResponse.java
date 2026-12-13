package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.domain.JobEvent;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.platform.JsonCodec;
import java.time.Instant;
import tools.jackson.databind.JsonNode;

public record JobEventResponse(
        long id, String eventType, JobStatus previousState, JobStatus newState, Instant occurredAt, JsonNode metadata) {

    public static JobEventResponse from(JobEvent event, JsonCodec jsonCodec) {
        return new JobEventResponse(
                event.id(),
                event.eventType(),
                event.previousState(),
                event.newState(),
                event.occurredAt(),
                event.metadata() == null ? null : jsonCodec.readTree(event.metadata()));
    }
}
