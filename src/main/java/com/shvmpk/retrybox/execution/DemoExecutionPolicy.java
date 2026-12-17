package com.shvmpk.retrybox.execution;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.retry.PermanentJobException;
import com.shvmpk.retrybox.retry.RetryableJobException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Opt-in simulator for demo jobs. The policy is a no-op unless {@code retrybox.demo.enabled} is
 * true and the payload carries a top-level {@code demo} object, so production jobs containing that
 * key behave like any other payload.
 */
@Component
public class DemoExecutionPolicy {

    private static final long SLEEP_SLICE_MILLIS = 50;

    private final RetryBoxProperties properties;

    public DemoExecutionPolicy(RetryBoxProperties properties) {
        this.properties = properties;
    }

    public void simulate(JobExecutionContext context) throws InterruptedException {
        if (!properties.demo().enabled()) {
            return;
        }
        JsonNode payload = context.payload();
        if (payload == null || !payload.isObject()) {
            return;
        }
        JsonNode demo = payload.get("demo");
        if (demo == null || !demo.isObject()) {
            return;
        }

        if (demo.path("permanentFailure").asBoolean(false)) {
            throw new PermanentJobException(
                    "Simulated permanent failure for demo job " + context.jobId());
        }

        int failFirstAttempts = Math.max(0, demo.path("failFirstAttempts").asInt(0));
        if (failFirstAttempts > 0 && context.attemptNumber() <= failFirstAttempts) {
            throw new RetryableJobException("Simulated transient failure on attempt "
                    + context.attemptNumber()
                    + " of "
                    + failFirstAttempts
                    + " for demo job "
                    + context.jobId());
        }

        long remainingMillis = Math.max(0, demo.path("durationMs").asLong(0));
        while (remainingMillis > 0) {
            context.checkCancellation();
            long slice = Math.min(remainingMillis, SLEEP_SLICE_MILLIS);
            Thread.sleep(slice);
            remainingMillis -= slice;
        }
        context.checkCancellation();
    }
}
