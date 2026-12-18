package com.shvmpk.retrybox.execution.handler;

import com.shvmpk.retrybox.execution.DemoExecutionPolicy;
import com.shvmpk.retrybox.execution.JobExecutionContext;
import com.shvmpk.retrybox.execution.JobHandler;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.platform.JsonPayloads;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Reference handler for outbound email notifications.
 *
 * <p>The handler validates the payload and represents the delivery boundary. A production adapter
 * replaces the completion log with a call to an email provider, using the job id as the provider's
 * idempotency key so a retried attempt cannot send the same message twice.
 */
@Component
public class EmailNotificationJobHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(EmailNotificationJobHandler.class);

    private final DemoExecutionPolicy demoExecutionPolicy;

    public EmailNotificationJobHandler(DemoExecutionPolicy demoExecutionPolicy) {
        this.demoExecutionPolicy = demoExecutionPolicy;
    }

    private static final Pattern EMAIL_ADDRESS = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    @Override
    public JobType type() {
        return JobType.EMAIL_NOTIFICATION;
    }

    @Override
    public void handle(JobExecutionContext context) throws InterruptedException {
        JsonNode payload = JsonPayloads.requireObject(context.payload());
        String recipient = JsonPayloads.requireText(payload, "recipient");
        if (!EMAIL_ADDRESS.matcher(recipient).matches()) {
            throw new IllegalArgumentException("Payload field 'recipient' must be a valid email address");
        }
        String subject = JsonPayloads.requireText(payload, "subject");
        String template = JsonPayloads.optionalText(payload, "template", "default");

        context.checkCancellation();
        demoExecutionPolicy.simulate(context);

        log.atInfo()
                .addKeyValue("jobId", context.jobId())
                .addKeyValue("recipientDomain", recipient.substring(recipient.indexOf('@') + 1))
                .addKeyValue("subjectLength", subject.length())
                .addKeyValue("template", template)
                .log("Email notification validated at the delivery boundary");
    }
}
