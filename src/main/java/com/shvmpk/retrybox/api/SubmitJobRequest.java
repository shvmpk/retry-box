package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.domain.JobType;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import tools.jackson.databind.JsonNode;

public record SubmitJobRequest(
        @NotNull JobType type,
        @NotNull JsonNode payload,
        @Min(1) Integer payloadSchemaVersion,
        @Min(0) @Max(1000) Integer priority,
        @Min(1) Integer maxAttempts,
        Instant scheduledAt) {}
