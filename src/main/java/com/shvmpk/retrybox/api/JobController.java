package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.platform.TenantAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/jobs")
@Tag(name = "Jobs", description = "Submission and lifecycle operations for background jobs")
public class JobController {

    private final JobService jobService;
    private final JobStreamService jobStreamService;
    private final JsonCodec jsonCodec;
    private final TenantAccess tenantAccess;

    public JobController(
            JobService jobService,
            JobStreamService jobStreamService,
            JsonCodec jsonCodec,
            TenantAccess tenantAccess) {
        this.jobService = jobService;
        this.jobStreamService = jobStreamService;
        this.jsonCodec = jsonCodec;
        this.tenantAccess = tenantAccess;
    }

    @PostMapping
    @Operation(
            summary = "Submit a job",
            description =
                    "Persists a job for asynchronous execution. Reusing an Idempotency-Key with an identical request returns the original job.")
    @ApiResponse(
            responseCode = "202",
            description = "Job accepted",
            headers = {
                @Header(
                        name = ApiHeaders.IDEMPOTENCY_REPLAYED,
                        description = "Present when an existing job was replayed")
            })
    @ApiResponse(responseCode = "200", description = "Idempotent replay of an existing job")
    @ApiResponse(
            responseCode = "400",
            description = "Invalid request",
            content = @Content(schema = @Schema(implementation = org.springframework.http.ProblemDetail.class)))
    @ApiResponse(
            responseCode = "409",
            description = "Idempotency key conflict",
            content = @Content(schema = @Schema(implementation = org.springframework.http.ProblemDetail.class)))
    @ApiResponse(
            responseCode = "429",
            description = "Tenant admission limit exceeded",
            content = @Content(schema = @Schema(implementation = org.springframework.http.ProblemDetail.class)))
    public ResponseEntity<JobResponse> submit(
            @Parameter(description = "Tenant that owns the job", required = true) @RequestHeader(ApiHeaders.TENANT_ID)
                    String tenantId,
            @Parameter(description = "Client-generated key that makes submission retry-safe")
                    @RequestHeader(value = ApiHeaders.IDEMPOTENCY_KEY, required = false)
                    String idempotencyKey,
            @Valid @RequestBody SubmitJobRequest request) {
        JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                tenantId,
                request.type(),
                jsonCodec.write(request.payload()),
                request.payloadSchemaVersion(),
                request.priority(),
                request.maxAttempts(),
                request.scheduledAt(),
                idempotencyKey));

        HttpHeaders headers = new HttpHeaders();
        headers.setLocation(URI.create("/api/jobs/" + result.job().id()));
        if (result.replay()) {
            headers.add(ApiHeaders.IDEMPOTENCY_REPLAYED, "true");
        }
        HttpStatus status = result.replay() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return new ResponseEntity<>(JobResponse.from(result.job(), jsonCodec), headers, status);
    }

    @GetMapping("/{jobId}")
    @Operation(summary = "Get job details")
    public JobResponse get(@RequestHeader(ApiHeaders.TENANT_ID) String tenantId, @PathVariable UUID jobId) {
        return JobResponse.from(jobService.get(tenantId, jobId), jsonCodec);
    }

    @GetMapping
    @Operation(summary = "List jobs for the current tenant")
    public JobPageResponse list(
            @RequestHeader(ApiHeaders.TENANT_ID) String tenantId,
            @RequestParam(required = false) JobStatus status,
            @RequestParam(required = false) JobType type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return JobPageResponse.from(jobService.list(tenantId, status, type, page, size), jsonCodec);
    }

    @PostMapping("/{jobId}/cancel")
    @Operation(
            summary = "Request job cancellation",
            description =
                    "Pending and retry-wait jobs are cancelled immediately. Running jobs receive a cooperative cancellation request and are interrupted at the next heartbeat.")
    @ApiResponse(responseCode = "202", description = "Cancellation applied or requested")
    @ApiResponse(responseCode = "409", description = "Job is already terminal")
    public ResponseEntity<JobResponse> cancel(
            @RequestHeader(ApiHeaders.TENANT_ID) String tenantId, @PathVariable UUID jobId) {
        Job job = jobService.cancel(tenantId, jobId);
        return ResponseEntity.accepted().body(JobResponse.from(job, jsonCodec));
    }

    @PostMapping("/{jobId}/retry")
    @Operation(
            summary = "Manually retry a dead job",
            description = "Extends the attempt budget and returns the job to PENDING without erasing attempt history.")
    @ApiResponse(responseCode = "202", description = "Job scheduled for another execution")
    @ApiResponse(responseCode = "409", description = "Job is not in DEAD state")
    public ResponseEntity<JobResponse> retry(
            @RequestHeader(ApiHeaders.TENANT_ID) String tenantId, @PathVariable UUID jobId) {
        Job job = jobService.retry(tenantId, jobId);
        HttpHeaders headers = new HttpHeaders();
        headers.setLocation(URI.create("/api/jobs/" + job.id()));
        return new ResponseEntity<>(JobResponse.from(job, jsonCodec), headers, HttpStatus.ACCEPTED);
    }

    @GetMapping("/{jobId}/attempts")
    @Operation(summary = "List execution attempts for a job")
    public List<JobAttemptResponse> attempts(
            @RequestHeader(ApiHeaders.TENANT_ID) String tenantId, @PathVariable UUID jobId) {
        return jobService.attempts(tenantId, jobId).stream()
                .map(JobAttemptResponse::from)
                .toList();
    }

    @GetMapping("/{jobId}/events")
    @Operation(summary = "List lifecycle events for a job")
    public List<JobEventResponse> events(
            @RequestHeader(ApiHeaders.TENANT_ID) String tenantId, @PathVariable UUID jobId) {
        return jobService.events(tenantId, jobId).stream()
                .map(event -> JobEventResponse.from(event, jsonCodec))
                .toList();
    }

    @GetMapping(value = "/{jobId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
            summary = "Stream live job lifecycle changes",
            description =
                    "Server-sent events for one job. EventSource clients cannot set custom headers, so the tenant may be supplied as the tenantId query parameter instead of X-Tenant-Id. Notifications are best-effort; clients should keep a polling fallback and reconcile after reconnecting.")
    @ApiResponse(responseCode = "200", description = "Server-sent event stream")
    @ApiResponse(responseCode = "404", description = "Job not found for the tenant")
    public SseEmitter stream(
            @Parameter(description = "Tenant that owns the job; preferred over the query parameter")
                    @RequestHeader(value = ApiHeaders.TENANT_ID, required = false)
                    String tenantHeader,
            @Parameter(description = "Tenant fallback for browser EventSource clients")
                    @RequestParam(value = "tenantId", required = false)
                    String tenantQuery,
            @PathVariable UUID jobId,
            HttpServletResponse response) {
        String tenantId = tenantAccess.require(tenantHeader != null ? tenantHeader : tenantQuery);
        jobService.get(tenantId, jobId);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        return jobStreamService.subscribe(tenantId, jobId);
    }
}
