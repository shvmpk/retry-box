package com.shvmpk.retrybox.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.shvmpk.retrybox.api.ApiHeaders;
import com.shvmpk.retrybox.job.JobFilter;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/**
 * Proves that a database outage rejects new API writes with a retryable response instead of losing
 * or partially persisting them, and that previously committed jobs remain readable and unchanged
 * once PostgreSQL returns.
 */
@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=false",
            "retrybox.messaging.enabled=false",
            "spring.datasource.hikari.connection-timeout=2000",
            "spring.datasource.hikari.validation-timeout=1000"
        })
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DatabaseOutageIntegrationTest extends PostgresTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JobRepository repository;

    @Test
    void rejectsNewSubmissionsDuringAnOutageAndPreservesAcceptedJobsAfterRecovery() throws Exception {
        UUID acceptedBeforeOutage = submit("before-outage", "report-before-outage");
        assertThat(repository.findById(acceptedBeforeOutage).orElseThrow().status())
                .isEqualTo(JobStatus.PENDING);

        stopDatabase();
        try {
            mockMvc.perform(post("/api/jobs")
                            .header(ApiHeaders.TENANT_ID, JobFixtures.TENANT)
                            .header(ApiHeaders.IDEMPOTENCY_KEY, "during-outage")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(reportPayload("report-during-outage")))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "5"))
                    .andExpect(jsonPath("$.type").value("urn:retrybox:problem:database-unavailable"));
        } finally {
            startDatabase();
        }

        await("database connections recover", this::databaseAcceptsWork);

        mockMvc.perform(get("/api/jobs/{jobId}", acceptedBeforeOutage).header(ApiHeaders.TENANT_ID, JobFixtures.TENANT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(acceptedBeforeOutage.toString()))
                .andExpect(jsonPath("$.status").value("PENDING"));

        UUID acceptedAfterOutage = submit("after-outage", "report-after-outage");
        assertThat(repository.findById(acceptedAfterOutage).orElseThrow().status())
                .isEqualTo(JobStatus.PENDING);
        assertThat(repository
                        .findPage(new JobFilter(JobFixtures.TENANT, null, null, 0, 10))
                        .totalElements())
                .isEqualTo(2);
    }

    private boolean databaseAcceptsWork() {
        try {
            repository.countByStatus(JobStatus.PENDING);
            return true;
        } catch (DataAccessException exception) {
            return false;
        }
    }

    private UUID submit(String idempotencyKey, String reportId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, JobFixtures.TENANT)
                        .header(ApiHeaders.IDEMPOTENCY_KEY, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reportPayload(reportId)))
                .andExpect(status().isAccepted())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .get("id")
                .asString());
    }

    private static String reportPayload(String reportId) {
        return """
                {
                  "type": "REPORT_GENERATION",
                  "payload": {"reportId": "%s", "format": "PDF"}
                }
                """.formatted(reportId);
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + AWAIT_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for " + description);
            }
        }
        fail("Timed out waiting for " + description);
    }
}
