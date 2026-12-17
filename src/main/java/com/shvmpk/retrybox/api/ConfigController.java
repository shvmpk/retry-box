package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.config.DeploymentLimits;
import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.application.JobTypeCatalog;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/config")
@Tag(name = "Configuration", description = "Deployment configuration for dashboard clients")
public class ConfigController {

    private final DeploymentLimits deploymentLimits;
    private final RetryBoxProperties properties;
    private final JobTypeCatalog jobTypeCatalog;

    public ConfigController(
            DeploymentLimits deploymentLimits, RetryBoxProperties properties, JobTypeCatalog jobTypeCatalog) {
        this.deploymentLimits = deploymentLimits;
        this.properties = properties;
        this.jobTypeCatalog = jobTypeCatalog;
    }

    @GetMapping
    @Operation(
            summary = "Get dashboard deployment configuration",
            description =
                    "Returns effective submission limits, enabled tenants, the default tenant, and the job-type catalog with starter templates.")
    public DeploymentConfigResponse config() {
        return DeploymentConfigResponse.from(
                deploymentLimits.current(), properties.tenants(), jobTypeCatalog.all());
    }
}
