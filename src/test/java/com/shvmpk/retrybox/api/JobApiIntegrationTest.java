package com.shvmpk.retrybox.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.JobCompletion;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=false",
            "retrybox.messaging.enabled=false",
            "retrybox.tenants.allowed=demo,tenant-b"
        })
@AutoConfigureMockMvc
class JobApiIntegrationTest extends PostgresTestSupport {

    private static final String TENANT = JobFixtures.TENANT;
    private static final String JOB_BODY = """
            {
              "type": "EMAIL_NOTIFICATION",
              "payload": {"recipient": "user@example.com", "subject": "Welcome"}
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JobRepository repository;

    @Test
    void submitsReadsListsAndExposesAttemptsAndEvents() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .header(ApiHeaders.IDEMPOTENCY_KEY, "welcome-email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_BODY))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", org.hamcrest.Matchers.matchesPattern("/api/jobs/.+")))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.attemptCount").value(0))
                .andExpect(jsonPath("$.maxAttempts").value(8))
                .andExpect(jsonPath("$.payload.recipient").value("user@example.com"))
                .andReturn();

        String jobId = readId(result);
        mockMvc.perform(get("/api/jobs/{id}", jobId).header(ApiHeaders.TENANT_ID, TENANT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(jobId))
                .andExpect(jsonPath("$.tenantId").value(TENANT));

        mockMvc.perform(get("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .param("status", "PENDING")
                        .param("type", "EMAIL_NOTIFICATION"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].id").value(jobId));

        mockMvc.perform(get("/api/jobs/{id}/attempts", jobId).header(ApiHeaders.TENANT_ID, TENANT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        mockMvc.perform(get("/api/jobs/{id}/events", jobId).header(ApiHeaders.TENANT_ID, TENANT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventType").value("SUBMITTED"))
                .andExpect(jsonPath("$[0].newState").value("PENDING"));
    }

    @Test
    void replaysIdenticalIdempotentSubmission() throws Exception {
        String firstId = readId(mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .header(ApiHeaders.IDEMPOTENCY_KEY, "replay-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_BODY))
                .andExpect(status().isAccepted())
                .andReturn());

        mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .header(ApiHeaders.IDEMPOTENCY_KEY, "replay-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_BODY))
                .andExpect(status().isOk())
                .andExpect(header().string(ApiHeaders.IDEMPOTENCY_REPLAYED, "true"))
                .andExpect(jsonPath("$.id").value(firstId));
    }

    @Test
    void rejectsConflictingIdempotencyKeyWithProblemDetail() throws Exception {
        mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .header(ApiHeaders.IDEMPOTENCY_KEY, "conflict-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_BODY))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .header(ApiHeaders.IDEMPOTENCY_KEY, "conflict-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "type": "EMAIL_NOTIFICATION",
                                  "payload": {"recipient": "other@example.com", "subject": "Welcome"}
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:retrybox:problem:idempotency-conflict"))
                .andExpect(jsonPath("$.title").value("Idempotency key conflict"));
    }

    @Test
    void rejectsInvalidSubmission() throws Exception {
        mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"payload\":{}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:retrybox:problem:validation-failed"))
                .andExpect(jsonPath("$.errors[0].field").value("type"));

        mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void isolatesTenants() throws Exception {
        String jobId = readId(mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_BODY))
                .andExpect(status().isAccepted())
                .andReturn());

        mockMvc.perform(get("/api/jobs/{id}", jobId).header(ApiHeaders.TENANT_ID, "tenant-b"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:retrybox:problem:job-not-found"));

        mockMvc.perform(get("/api/jobs").header(ApiHeaders.TENANT_ID, "tenant-b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void cancelsPendingJobAndRejectsCancelOfTerminalJob() throws Exception {
        String jobId = readId(mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_BODY))
                .andExpect(status().isAccepted())
                .andReturn());

        mockMvc.perform(post("/api/jobs/{id}/cancel", jobId).header(ApiHeaders.TENANT_ID, TENANT))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        mockMvc.perform(post("/api/jobs/{id}/cancel", jobId).header(ApiHeaders.TENANT_ID, TENANT))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:retrybox:problem:invalid-job-state"));
    }

    @Test
    void manuallyRetriesDeadJobThroughApi() throws Exception {
        String jobId = readId(mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_BODY))
                .andExpect(status().isAccepted())
                .andReturn());
        ClaimedJob claim = repository
                .claimNext(Instant.now(), "worker-a", Duration.ofSeconds(30))
                .orElseThrow();
        repository.complete(new JobCompletion(
                claim.job().id(),
                claim.job().claimGeneration(),
                claim.job().lockedBy(),
                claim.attemptId(),
                JobStatus.DEAD,
                Instant.now(),
                null,
                "PermanentJobException: invalid",
                "PermanentJobException",
                "invalid",
                AttemptOutcome.FAILED,
                Duration.ofMillis(5),
                Instant.now()));
        assertThat(repository
                        .findById(java.util.UUID.fromString(jobId))
                        .orElseThrow()
                        .status())
                .isEqualTo(JobStatus.DEAD);

        mockMvc.perform(post("/api/jobs/{id}/retry", jobId).header(ApiHeaders.TENANT_ID, TENANT))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.maxAttempts").value(4));
    }

    private String readId(MvcResult result) throws Exception {
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        return body.get("id").asString();
    }
}
