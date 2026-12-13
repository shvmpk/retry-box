package com.shvmpk.retrybox.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.shvmpk.retrybox.api.ApiHeaders;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobEventType;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=true",
            "retrybox.messaging.enabled=false",
            "retrybox.worker.concurrency=4",
            "retrybox.worker.queue-capacity=4",
            "retrybox.worker.poll-interval=100ms",
            "retrybox.worker.lease-duration=2s",
            "retrybox.worker.heartbeat-interval=500ms",
            "retrybox.worker.max-execution-time=30s",
            "retrybox.worker.shutdown-grace=5s",
            "retrybox.recovery.sweep-interval=200ms",
            "retrybox.recovery.retry-sweep-interval=100ms",
            "retrybox.retry.initial-delay=200ms",
            "retrybox.retry.max-delay=1s"
        })
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class JobExecutionIntegrationTest extends PostgresTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(15);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JobRepository repository;

    @Test
    void executesSubmittedJobToCompletion() throws Exception {
        UUID jobId = submit("""
                {
                  "type": "EMAIL_NOTIFICATION",
                  "payload": {"recipient": "user@example.com", "subject": "Welcome"}
                }
                """, "success-key");

        Job completed = await(jobId, job -> job.status() == JobStatus.COMPLETED);

        assertThat(completed.attemptCount()).isEqualTo(1);
        assertThat(completed.completedAt()).isNotNull();
        assertThat(completed.lockedBy()).isNull();
        assertThat(completed.leaseExpiresAt()).isNull();
        assertThat(repository.findAttempts(jobId)).singleElement().satisfies(attempt -> {
            assertThat(attempt.outcome()).isEqualTo(AttemptOutcome.SUCCEEDED);
            assertThat(attempt.finishedAt()).isNotNull();
            assertThat(attempt.claimGeneration()).isPositive();
        });
        assertThat(repository.findEvents(jobId))
                .extracting(event -> event.eventType())
                .containsExactly(
                        JobEventType.SUBMITTED.name(), JobEventType.CLAIMED.name(), JobEventType.COMPLETED.name());
    }

    @Test
    void movesPermanentlyInvalidPayloadToDeadWithoutRetry() throws Exception {
        UUID jobId = submit("""
                {
                  "type": "EMAIL_NOTIFICATION",
                  "payload": {"subject": "Missing recipient"}
                }
                """, "invalid-payload-key");

        Job dead = await(jobId, job -> job.status() == JobStatus.DEAD);

        assertThat(dead.attemptCount()).isEqualTo(1);
        assertThat(dead.lastError()).contains("recipient");
        assertThat(dead.completedAt()).isNotNull();
        assertThat(repository.findAttempts(jobId))
                .singleElement()
                .satisfies(attempt -> assertThat(attempt.outcome()).isEqualTo(AttemptOutcome.FAILED));
        assertThat(repository.findEvents(jobId))
                .extracting(event -> event.eventType())
                .doesNotContain(JobEventType.RETRY_SCHEDULED.name());
    }

    @Test
    void executesManyJobsConcurrentlyWithoutDuplicateAttempts() throws Exception {
        int jobCount = 16;
        List<UUID> jobIds = new ArrayList<>();
        for (int index = 0; index < jobCount; index++) {
            jobIds.add(submit("""
                    {
                      "type": "REPORT_GENERATION",
                      "payload": {"reportId": "report-%d", "format": "PDF"}
                    }
                    """.formatted(index), "concurrent-" + index));
        }

        for (UUID jobId : jobIds) {
            Job completed = await(jobId, job -> job.status().isTerminal());
            assertThat(completed.status()).isEqualTo(JobStatus.COMPLETED);
            assertThat(completed.attemptCount()).isEqualTo(1);
            assertThat(repository.findAttempts(jobId)).hasSize(1);
        }
    }

    private UUID submit(String body, String idempotencyKey) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, JobFixtures.TENANT)
                        .header(ApiHeaders.IDEMPOTENCY_KEY, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .get("id")
                .asString());
    }

    private Job await(UUID jobId, Predicate<Job> condition) throws InterruptedException {
        Instant deadline = Instant.now().plus(AWAIT_TIMEOUT);
        Job last = null;
        while (Instant.now().isBefore(deadline)) {
            last = repository.findById(jobId).orElseThrow();
            if (condition.test(last)) {
                return last;
            }
            Thread.sleep(50);
        }
        fail("Job %s did not reach the expected state; last state: %s", jobId, last);
        return null;
    }
}
