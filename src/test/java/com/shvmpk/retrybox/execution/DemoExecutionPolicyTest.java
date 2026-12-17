package com.shvmpk.retrybox.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.execution.handler.EmailNotificationJobHandler;
import com.shvmpk.retrybox.execution.handler.FileProcessingJobHandler;
import com.shvmpk.retrybox.execution.handler.ReportGenerationJobHandler;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.retry.PermanentJobException;
import com.shvmpk.retrybox.retry.RetryableJobException;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class DemoExecutionPolicyTest {

    private static final Instant NOW = Instant.parse("2026-05-01T10:00:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void isNoOpWhenDemoModeIsDisabled() {
        DemoExecutionPolicy policy = new DemoExecutionPolicy(TestProperties.defaults());
        JobExecutionContext context = context(
                "{\"demo\":{\"durationMs\":5000,\"failFirstAttempts\":5,\"permanentFailure\":true}}",
                1,
                () -> false);

        assertThatCode(() -> policy.simulate(context)).doesNotThrowAnyException();
    }

    @Test
    void isNoOpWithoutADemoObjectWhenEnabled() {
        DemoExecutionPolicy policy = enabledPolicy();

        assertThatCode(() -> policy.simulate(context("{\"subject\":\"hello\"}", 1, () -> false)))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.simulate(context("{\"demo\":\"ignored\"}", 1, () -> false)))
                .doesNotThrowAnyException();
    }

    @Test
    void sleepsForDurationInCancellableSlices() throws Exception {
        DemoExecutionPolicy policy = enabledPolicy();
        JobExecutionContext context = context("{\"demo\":{\"durationMs\":80}}", 1, () -> false);

        long started = System.nanoTime();
        policy.simulate(context);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(elapsedMillis).isGreaterThanOrEqualTo(50);
    }

    @Test
    void checksCancellationBetweenDurationSlices() {
        DemoExecutionPolicy policy = enabledPolicy();
        AtomicInteger checks = new AtomicInteger();
        BooleanSupplier cancellation = () -> checks.incrementAndGet() >= 2;
        JobExecutionContext context =
                context("{\"demo\":{\"durationMs\":5000}}", 1, cancellation);

        long started = System.nanoTime();
        assertThatThrownBy(() -> policy.simulate(context))
                .isInstanceOf(JobCancelledException.class)
                .hasMessageContaining("Cancellation was requested");
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(elapsedMillis).isLessThan(1000);
        assertThat(checks.get()).isEqualTo(2);
    }

    @Test
    void failsRetryablyUntilConfiguredAttemptThresholdIsPassed() {
        DemoExecutionPolicy policy = enabledPolicy();
        String payload = "{\"demo\":{\"failFirstAttempts\":2}}";

        assertThatThrownBy(() -> policy.simulate(context(payload, 1, () -> false)))
                .isInstanceOf(RetryableJobException.class)
                .hasMessageContaining("attempt 1 of 2");
        assertThatThrownBy(() -> policy.simulate(context(payload, 2, () -> false)))
                .isInstanceOf(RetryableJobException.class)
                .hasMessageContaining("attempt 2 of 2");
        assertThatCode(() -> policy.simulate(context(payload, 3, () -> false)))
                .doesNotThrowAnyException();
    }

    @Test
    void throwsPermanentFailureWhenRequested() {
        DemoExecutionPolicy policy = enabledPolicy();
        JobExecutionContext context = context(
                "{\"demo\":{\"permanentFailure\":true,\"failFirstAttempts\":2}}",
                1,
                () -> false);

        assertThatThrownBy(() -> policy.simulate(context))
                .isInstanceOf(PermanentJobException.class)
                .hasMessageContaining("Simulated permanent failure");
    }

    @Test
    void handlersRunPolicyAfterPayloadValidation() throws Exception {
        DemoExecutionPolicy policy = enabledPolicy();
        EmailNotificationJobHandler email = new EmailNotificationJobHandler(policy);
        String emailPayload = "{\"recipient\":\"user@example.com\",\"subject\":\"Hello\",\"demo\":{\"failFirstAttempts\":1}}";

        assertThatThrownBy(() -> email.handle(context(emailPayload, 1, () -> false)))
                .isInstanceOf(RetryableJobException.class);
        assertThatThrownBy(() -> email.handle(context(
                        "{\"recipient\":\"not-an-email\",\"subject\":\"Hello\",\"demo\":{\"permanentFailure\":true}}",
                        1,
                        () -> false)))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(PermanentJobException.class);
    }

    @Test
    void reportAndFileHandlersRunPolicyAfterPayloadValidation() throws Exception {
        DemoExecutionPolicy policy = enabledPolicy();
        ReportGenerationJobHandler report = new ReportGenerationJobHandler(policy);
        FileProcessingJobHandler file = new FileProcessingJobHandler(policy);

        assertThatThrownBy(() -> report.handle(context(
                        "{\"reportId\":\"report-1\",\"format\":\"PDF\",\"demo\":{\"failFirstAttempts\":1}}",
                        1,
                        () -> false)))
                .isInstanceOf(RetryableJobException.class);
        assertThatThrownBy(() -> report.handle(context(
                        "{\"reportId\":\"report-1\",\"format\":\"XLSX\",\"demo\":{\"permanentFailure\":true}}",
                        1,
                        () -> false)))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(PermanentJobException.class);
        assertThatThrownBy(() -> file.handle(context(
                        "{\"fileId\":\"file-1\",\"operation\":\"INDEX\",\"demo\":{\"failFirstAttempts\":1}}",
                        1,
                        () -> false)))
                .isInstanceOf(RetryableJobException.class);
        assertThatThrownBy(() -> file.handle(context(
                        "{\"fileId\":\"file-1\",\"operation\":\"DELETE\",\"demo\":{\"permanentFailure\":true}}",
                        1,
                        () -> false)))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(PermanentJobException.class);
    }

    private DemoExecutionPolicy enabledPolicy() {
        return new DemoExecutionPolicy(
                TestProperties.withDemo(new RetryBoxProperties.Demo(true, "demo")));
    }

    private JobExecutionContext context(
            String payload, int attemptNumber, BooleanSupplier cancellationRequested) {
        Job job = JobFixtures.job(
                UUID.randomUUID(),
                JobType.EMAIL_NOTIFICATION,
                payload,
                JobStatus.RUNNING,
                attemptNumber,
                5,
                NOW,
                NOW,
                "idem-" + attemptNumber,
                null,
                JobFixtures.WORKER,
                1L);
        return new JobExecutionContext(
                job,
                UUID.randomUUID(),
                attemptNumber,
                JobFixtures.WORKER,
                objectMapper.readTree(payload),
                cancellationRequested);
    }
}
