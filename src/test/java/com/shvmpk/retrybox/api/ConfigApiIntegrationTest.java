package com.shvmpk.retrybox.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.shvmpk.retrybox.support.PostgresTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=false",
            "retrybox.messaging.enabled=false",
            "retrybox.tenants.allowed=alpha,beta"
        })
@AutoConfigureMockMvc
class ConfigApiIntegrationTest extends PostgresTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void exposesLimitsTenantsAndJobTypeCatalogWithoutTenantHeader() throws Exception {
        mockMvc.perform(get("/api/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenants[0]").value("alpha"))
                .andExpect(jsonPath("$.tenants[1]").value("beta"))
                .andExpect(jsonPath("$.defaultTenant").value("alpha"))
                .andExpect(jsonPath("$.limits.maxAttempts").value(20))
                .andExpect(jsonPath("$.limits.maxPayloadBytes").value(65536))
                .andExpect(jsonPath("$.limits.maxPageSize").value(100))
                .andExpect(jsonPath("$.limits.priorityMax").value(1000))
                .andExpect(jsonPath("$.limits.maxPendingPerTenant").value(10000))
                .andExpect(jsonPath("$.limits.supportedPayloadSchemaVersion").value(1))
                .andExpect(jsonPath("$.jobTypes.length()").value(3))
                .andExpect(jsonPath("$.jobTypes[?(@.type=='EMAIL_NOTIFICATION')].label")
                        .value("Email notification"))
                .andExpect(jsonPath("$.jobTypes[?(@.type=='EMAIL_NOTIFICATION')].defaultMaxAttempts")
                        .value(8))
                .andExpect(jsonPath("$.jobTypes[?(@.type=='EMAIL_NOTIFICATION')].template.recipient")
                        .value("user@example.com"))
                .andExpect(jsonPath("$.jobTypes[?(@.type=='REPORT_GENERATION')].defaultMaxAttempts")
                        .value(3))
                .andExpect(jsonPath("$.jobTypes[?(@.type=='REPORT_GENERATION')].template.format")
                        .value("PDF"))
                .andExpect(jsonPath("$.jobTypes[?(@.type=='FILE_PROCESSING')].defaultMaxAttempts")
                        .value(5))
                .andExpect(jsonPath("$.jobTypes[?(@.type=='FILE_PROCESSING')].template.operation")
                        .value("INDEX"));
    }
}
