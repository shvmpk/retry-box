package com.shvmpk.retrybox.job.application;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.domain.JobType;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Server-owned metadata for the supported job types. Labels, starter templates, and default
 * attempts come from the deployment configuration so the dashboard never has to guess them.
 */
@Component
public class JobTypeCatalog {

    public static final int DEFAULT_PRIORITY = 100;

    private final RetryBoxProperties properties;

    public JobTypeCatalog(RetryBoxProperties properties) {
        this.properties = properties;
    }

    public List<Descriptor> all() {
        return Arrays.stream(JobType.values()).map(this::describe).toList();
    }

    public Descriptor describe(JobType type) {
        RetryBoxProperties.RetryPolicyOverride policy = properties.retry().policyFor(type.policyKey());
        return new Descriptor(
                type,
                label(type),
                description(type),
                policy.defaultMaxAttempts(),
                DEFAULT_PRIORITY,
                template(type));
    }

    private static String label(JobType type) {
        return switch (type) {
            case EMAIL_NOTIFICATION -> "Email notification";
            case REPORT_GENERATION -> "Report generation";
            case FILE_PROCESSING -> "File processing";
        };
    }

    private static String description(JobType type) {
        return switch (type) {
            case EMAIL_NOTIFICATION -> "Validate and deliver a transactional email using a named template.";
            case REPORT_GENERATION -> "Render a report artifact in PDF or CSV format.";
            case FILE_PROCESSING -> "Run an indexing, scanning, or transcription operation on a stored file.";
        };
    }

    private static Map<String, Object> template(JobType type) {
        return switch (type) {
            case EMAIL_NOTIFICATION -> Map.of(
                    "recipient", "user@example.com",
                    "subject", "Welcome",
                    "template", "default");
            case REPORT_GENERATION -> Map.of(
                    "reportId", "report-2026-12",
                    "format", "PDF");
            case FILE_PROCESSING -> Map.of(
                    "fileId", "file-123",
                    "operation", "INDEX");
        };
    }

    public record Descriptor(
            JobType type,
            String label,
            String description,
            int defaultMaxAttempts,
            int defaultPriority,
            Map<String, Object> template) {}
}
