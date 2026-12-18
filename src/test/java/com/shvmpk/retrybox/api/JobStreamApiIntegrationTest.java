package com.shvmpk.retrybox.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.shvmpk.retrybox.persistence.PostgresJobChangeFeed;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.util.function.BooleanSupplier;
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
class JobStreamApiIntegrationTest extends PostgresTestSupport {

    private static final String TENANT = JobFixtures.TENANT;
    private static final String JOB_BODY = """
            {
              "type": "EMAIL_NOTIFICATION",
              "payload": {"recipient": "user@example.com", "subject": "Live updates"}
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PostgresJobChangeFeed changeFeed;

    @Test
    void streamsLifecycleChangesForTheSubscribedJob() throws Exception {
        String jobId = submit();

        MvcResult stream = mockMvc.perform(get("/api/jobs/{id}/stream", jobId)
                        .param("tenantId", TENANT)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(header().string("Cache-Control", "no-cache"))
                .andExpect(header().string("X-Accel-Buffering", "no"))
                .andReturn();

        awaitContains(stream, "ready", Duration.ofSeconds(5));
        awaitTrue(changeFeed::isListening, Duration.ofSeconds(10));

        mockMvc.perform(post("/api/jobs/{id}/cancel", jobId).header(ApiHeaders.TENANT_ID, TENANT))
                .andExpect(status().isAccepted());

        awaitContains(stream, "job-change", Duration.ofSeconds(5));
        awaitContains(stream, "CANCELLED", Duration.ofSeconds(5));
        assertThat(stream.getResponse().getContentAsString()).contains(jobId);
    }

    @Test
    void acceptsTheTenantHeaderWithoutAQueryParameter() throws Exception {
        String jobId = submit();

        mockMvc.perform(get("/api/jobs/{id}/stream", jobId)
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted());
    }

    @Test
    void rejectsMissingOrForeignTenantBeforeOpeningTheStream() throws Exception {
        String jobId = submit();

        mockMvc.perform(get("/api/jobs/{id}/stream", jobId)
                        .header(ApiHeaders.TENANT_ID, "tenant-b")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/jobs/{id}/stream", jobId)
                        .header(ApiHeaders.TENANT_ID, "tenant-b")
                        .param("tenantId", TENANT)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/jobs/{id}/stream", jobId).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isBadRequest());
    }

    private String submit() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JOB_BODY))
                .andExpect(status().isAccepted())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        return body.get("id").asText();
    }

    private static void awaitContains(MvcResult result, String expected, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (result.getResponse().getContentAsString().contains(expected)) {
                return;
            }
            Thread.sleep(50);
        }
        fail("SSE stream did not contain '%s'; body was: %s"
                .formatted(expected, result.getResponse().getContentAsString()));
    }

    private static void awaitTrue(BooleanSupplier condition, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        fail("Condition was not met within " + timeout);
    }
}
