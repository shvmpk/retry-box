package com.shvmpk.retrybox.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shvmpk.retrybox.config.RetryBoxProperties;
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
                "{\"demo\":{\"durationMs\":5000,\"failFirstAttempts\":5,\"permanentFailure\":true}}", 1, () -> false);

        assertThatCode(() -> policy.apply(context)).doesNotThrowAnyException();
    }

    @Test
    void isNoOpWithoutADemoObjectWhenEnabled() {
        DemoExecutionPolicy policy = enabledPolicy();

        assertThatCode(() -> policy.apply(context("{\"subject\":\"hello\"}", 1, () -> false)))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.apply(context("{\"demo\":\"ignored\"}", 1, () -> false)))
                .doesNotThrowAnyException();
    }

    @Test
    void sleepsForDurationInCancellableSlices() throws Exception {
        DemoExecutionPolicy policy = enabledPolicy();
        JobExecutionContext context = context("{\"demo\":{\"durationMs\":80}}", 1, () -> false);

        long started = System.nanoTime();
        policy.apply(context);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(elapsedMillis).isGreaterThanOrEqualTo(50);
    }

    @Test
    void checksCancellationBetweenDurationSlices() {
        DemoExecutionPolicy policy = enabledPolicy();
        AtomicInteger checks = new AtomicInteger();
        BooleanSupplier cancellation = () -> checks.incrementAndGet() >= 2;
        JobExecutionContext context = context("{\"demo\":{\"durationMs\":5000}}", 1, cancellation);

        long started = System.nanoTime();
        assertThatThrownBy(() -> policy.apply(context))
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

        assertThatThrownBy(() -> policy.apply(context(payload, 1, () -> false)))
                .isInstanceOf(RetryableJobException.class)
                .hasMessageContaining("attempt 1 of 2");
        assertThatThrownBy(() -> policy.apply(context(payload, 2, () -> false)))
                .isInstanceOf(RetryableJobException.class)
                .hasMessageContaining("attempt 2 of 2");
        assertThatCode(() -> policy.apply(context(payload, 3, () -> false))).doesNotThrowAnyException();
    }

    @Test
    void throwsPermanentFailureWhenRequested() {
        DemoExecutionPolicy policy = enabledPolicy();
        JobExecutionContext context =
                context("{\"demo\":{\"permanentFailure\":true,\"failFirstAttempts\":2}}", 1, () -> false);

        assertThatThrownBy(() -> policy.apply(context))
                .isInstanceOf(PermanentJobException.class)
                .hasMessageContaining("Simulated permanent failure");
    }

    private DemoExecutionPolicy enabledPolicy() {
        return new DemoExecutionPolicy(TestProperties.withDemo(new RetryBoxProperties.Demo(true, "demo")));
    }

    private JobExecutionContext context(String payload, int attemptNumber, BooleanSupplier cancellationRequested) {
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
