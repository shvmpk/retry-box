package com.shvmpk.retrybox.execution.handler;

import com.shvmpk.retrybox.execution.DemoExecutionPolicy;
import com.shvmpk.retrybox.execution.JobExecutionContext;
import com.shvmpk.retrybox.execution.JobHandler;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.platform.JsonPayloads;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Reference handler for report generation.
 *
 * <p>The external report store is intentionally out of scope for Stage 1. This handler validates
 * the request and marks the render boundary; a production adapter would write the artifact to
 * durable storage and make the write idempotent by job id.
 */
@Component
public class ReportGenerationJobHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(ReportGenerationJobHandler.class);

    private final DemoExecutionPolicy demoExecutionPolicy;

    public ReportGenerationJobHandler(DemoExecutionPolicy demoExecutionPolicy) {
        this.demoExecutionPolicy = demoExecutionPolicy;
    }

    private static final Set<String> SUPPORTED_FORMATS = Set.of("PDF", "CSV");

    @Override
    public JobType type() {
        return JobType.REPORT_GENERATION;
    }

    @Override
    public void handle(JobExecutionContext context) throws InterruptedException {
        JsonNode payload = JsonPayloads.requireObject(context.payload());
        String reportId = JsonPayloads.requireText(payload, "reportId");
        String format = JsonPayloads.requireOneOf(payload, "format", SUPPORTED_FORMATS);

        context.checkCancellation();
        demoExecutionPolicy.simulate(context);

        log.atInfo()
                .addKeyValue("jobId", context.jobId())
                .addKeyValue("reportId", reportId)
                .addKeyValue("format", format)
                .log("Report generation request validated at the render boundary");
    }
}
