package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.config.DeploymentLimits;
import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.application.JobTypeCatalog;
import com.shvmpk.retrybox.job.domain.JobType;
import java.util.List;
import java.util.Map;

public record DeploymentConfigResponse(
        LimitsResponse limits,
        List<String> tenants,
        String defaultTenant,
        List<JobTypeResponse> jobTypes) {

    public static DeploymentConfigResponse from(
            DeploymentLimits.Limits limits, RetryBoxProperties.Tenants tenants, List<JobTypeCatalog.Descriptor> types) {
        return new DeploymentConfigResponse(
                new LimitsResponse(
                        limits.maxAttempts(),
                        limits.maxPayloadBytes(),
                        limits.maxPageSize(),
                        limits.priorityMax(),
                        limits.maxPendingPerTenant(),
                        limits.supportedPayloadSchemaVersion()),
                tenants.allowed(),
                tenants.defaultTenant(),
                types.stream().map(JobTypeResponse::from).toList());
    }

    public record LimitsResponse(
            int maxAttempts,
            int maxPayloadBytes,
            int maxPageSize,
            int priorityMax,
            int maxPendingPerTenant,
            int supportedPayloadSchemaVersion) {}

    public record JobTypeResponse(
            JobType type,
            String label,
            String description,
            int defaultMaxAttempts,
            int defaultPriority,
            Map<String, Object> template) {

        static JobTypeResponse from(JobTypeCatalog.Descriptor descriptor) {
            return new JobTypeResponse(
                    descriptor.type(),
                    descriptor.label(),
                    descriptor.description(),
                    descriptor.defaultMaxAttempts(),
                    descriptor.defaultPriority(),
                    descriptor.template());
        }
    }
}
