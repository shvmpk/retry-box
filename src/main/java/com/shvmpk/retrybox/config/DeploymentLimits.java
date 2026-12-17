package com.shvmpk.retrybox.config;

import org.springframework.stereotype.Component;

/**
 * Effective deployment limits derived from configuration. Frontend and dashboard responses read the
 * same values from here so business limits cannot drift between endpoints.
 */
@Component
public class DeploymentLimits {

    public static final int MAX_PRIORITY = 1000;
    public static final int SUPPORTED_PAYLOAD_SCHEMA_VERSION = 1;

    private final RetryBoxProperties properties;

    public DeploymentLimits(RetryBoxProperties properties) {
        this.properties = properties;
    }

    public Limits current() {
        return new Limits(
                properties.retry().maxAllowedAttempts(),
                properties.admission().maxPayloadBytes(),
                properties.admission().maxPageSize(),
                MAX_PRIORITY,
                properties.admission().maxPendingPerTenant(),
                SUPPORTED_PAYLOAD_SCHEMA_VERSION);
    }

    public record Limits(
            int maxAttempts,
            int maxPayloadBytes,
            int maxPageSize,
            int priorityMax,
            int maxPendingPerTenant,
            int supportedPayloadSchemaVersion) {}
}
