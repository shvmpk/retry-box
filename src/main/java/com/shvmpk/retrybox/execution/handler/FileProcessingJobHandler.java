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
 * Reference handler for document and file processing.
 *
 * <p>Validates the storage reference and operation, then represents the processing boundary. A
 * production adapter would stream the object from object storage and record its derived artifact.
 */
@Component
public class FileProcessingJobHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(FileProcessingJobHandler.class);

    private final DemoExecutionPolicy demoExecutionPolicy;

    public FileProcessingJobHandler(DemoExecutionPolicy demoExecutionPolicy) {
        this.demoExecutionPolicy = demoExecutionPolicy;
    }

    private static final Set<String> SUPPORTED_OPERATIONS = Set.of("INDEX", "SCAN", "TRANSCRIBE");

    @Override
    public JobType type() {
        return JobType.FILE_PROCESSING;
    }

    @Override
    public void handle(JobExecutionContext context) throws InterruptedException {
        JsonNode payload = JsonPayloads.requireObject(context.payload());
        String fileId = JsonPayloads.requireText(payload, "fileId");
        String operation = JsonPayloads.requireOneOf(payload, "operation", SUPPORTED_OPERATIONS);

        context.checkCancellation();
        demoExecutionPolicy.simulate(context);

        log.atInfo()
                .addKeyValue("jobId", context.jobId())
                .addKeyValue("fileId", fileId)
                .addKeyValue("operation", operation)
                .log("File processing request validated at the processing boundary");
    }
}
