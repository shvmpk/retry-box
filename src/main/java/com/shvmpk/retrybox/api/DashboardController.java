package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.application.DashboardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/dashboard")
@Tag(name = "Dashboard", description = "Read-only operational overview for the current tenant")
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping("/summary")
    @Operation(
            summary = "Get tenant dashboard summary",
            description =
                    "Returns current job inventory, due backlog age, last-24-hour lifecycle counts, and effective submission limits.")
    @ApiResponse(responseCode = "200", description = "Dashboard summary")
    @ApiResponse(
            responseCode = "400",
            description = "Invalid tenant header",
            content = @Content(schema = @Schema(implementation = org.springframework.http.ProblemDetail.class)))
    @ApiResponse(
            responseCode = "503",
            description = "Database temporarily unavailable",
            content = @Content(schema = @Schema(implementation = org.springframework.http.ProblemDetail.class)))
    public DashboardSummaryResponse summary(
            @Parameter(description = "Tenant that owns the jobs", required = true) @RequestHeader(ApiHeaders.TENANT_ID)
                    String tenantId) {
        return DashboardSummaryResponse.from(dashboardService.summary(tenantId));
    }

    @GetMapping("/activity")
    @Operation(
            summary = "Get hourly lifecycle activity",
            description = "Returns hourly submitted, completed, dead, cancelled, and retried counts for the tenant.")
    @ApiResponse(responseCode = "200", description = "Activity buckets")
    @ApiResponse(
            responseCode = "400",
            description = "Invalid tenant header or hour range",
            content = @Content(schema = @Schema(implementation = org.springframework.http.ProblemDetail.class)))
    @ApiResponse(
            responseCode = "503",
            description = "Database temporarily unavailable",
            content = @Content(schema = @Schema(implementation = org.springframework.http.ProblemDetail.class)))
    public DashboardActivityResponse activity(
            @Parameter(description = "Tenant that owns the jobs", required = true) @RequestHeader(ApiHeaders.TENANT_ID)
                    String tenantId,
            @Parameter(description = "Window size in hours, from 1 to 168") @RequestParam(defaultValue = "24")
                    int hours) {
        return DashboardActivityResponse.from(dashboardService.activity(tenantId, hours));
    }
}
