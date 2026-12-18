package com.shvmpk.retrybox.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=false",
            "retrybox.messaging.enabled=false",
            "retrybox.tenants.allowed=demo,tenant-b"
        })
@AutoConfigureMockMvc
class DashboardApiIntegrationTest extends PostgresTestSupport {

    private static final String TENANT = JobFixtures.TENANT;
    private static final String EMAIL_JOB = """
            {
              "type": "EMAIL_NOTIFICATION",
              "payload": {"recipient": "user@example.com", "subject": "Welcome"}
            }
            """;
    private static final String REPORT_JOB = """
            {
              "type": "REPORT_GENERATION",
              "payload": {"reportId": "report-2026-12", "format": "PDF"}
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void summarizesInventoryWindowAndLimitsForTheTenant() throws Exception {
        submit(EMAIL_JOB);
        submit(REPORT_JOB);

        mockMvc.perform(get("/api/dashboard/summary").header(ApiHeaders.TENANT_ID, TENANT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(TENANT))
                .andExpect(jsonPath("$.generatedAt").isString())
                .andExpect(jsonPath("$.statusCounts.PENDING").value(2))
                .andExpect(jsonPath("$.statusCounts.RUNNING").value(0))
                .andExpect(jsonPath("$.statusCounts.RETRY_WAIT").value(0))
                .andExpect(jsonPath("$.statusCounts.COMPLETED").value(0))
                .andExpect(jsonPath("$.statusCounts.DEAD").value(0))
                .andExpect(jsonPath("$.statusCounts.CANCELLED").value(0))
                .andExpect(jsonPath("$.oldestDuePendingAgeSeconds").isNumber())
                .andExpect(jsonPath("$.window.hours").value(24))
                .andExpect(jsonPath("$.window.submitted").value(2))
                .andExpect(jsonPath("$.window.completed").value(0))
                .andExpect(jsonPath("$.window.dead").value(0))
                .andExpect(jsonPath("$.window.cancelled").value(0))
                .andExpect(jsonPath("$.window.retriesScheduled").value(0))
                .andExpect(jsonPath("$.limits.maxAttempts").value(20))
                .andExpect(jsonPath("$.limits.maxPayloadBytes").value(65536))
                .andExpect(jsonPath("$.limits.maxPageSize").value(100))
                .andExpect(jsonPath("$.limits.priorityMax").value(1000))
                .andExpect(jsonPath("$.limits.supportedPayloadSchemaVersion").value(1));
    }

    @Test
    void isolatesDashboardCountsByTenant() throws Exception {
        submit(EMAIL_JOB);

        mockMvc.perform(get("/api/dashboard/summary").header(ApiHeaders.TENANT_ID, "tenant-b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statusCounts.PENDING").value(0))
                .andExpect(jsonPath("$.oldestDuePendingAgeSeconds").doesNotExist())
                .andExpect(jsonPath("$.window.submitted").value(0));

        mockMvc.perform(get("/api/dashboard/activity")
                        .header(ApiHeaders.TENANT_ID, "tenant-b")
                        .param("hours", "6"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points[*].submitted")
                        .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is(0))));
    }

    @Test
    void returnsZeroFilledHourlyActivity() throws Exception {
        submit(EMAIL_JOB);

        mockMvc.perform(get("/api/dashboard/activity")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .param("hours", "6"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(TENANT))
                .andExpect(jsonPath("$.bucket").value("hour"))
                .andExpect(jsonPath("$.from").isString())
                .andExpect(jsonPath("$.to").isString())
                .andExpect(jsonPath("$.points.length()").value(7))
                .andExpect(jsonPath("$.points[0].bucketStart").isString())
                .andExpect(jsonPath("$.points[*].submitted").value(org.hamcrest.Matchers.hasItem(1)));
    }

    @Test
    void rejectsOutOfRangeHoursAndInvalidTenantsWithProblemDetails() throws Exception {
        mockMvc.perform(get("/api/dashboard/activity")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .param("hours", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:retrybox:problem:invalid-request"));

        mockMvc.perform(get("/api/dashboard/summary").header(ApiHeaders.TENANT_ID, "not a tenant"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:retrybox:problem:invalid-request"));

        mockMvc.perform(get("/api/dashboard/summary")).andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/dashboard/summary").header(ApiHeaders.TENANT_ID, "disabled-tenant"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Tenant 'disabled-tenant' is not enabled for this deployment"));
    }

    private void submit(String body) throws Exception {
        mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted());
    }
}
