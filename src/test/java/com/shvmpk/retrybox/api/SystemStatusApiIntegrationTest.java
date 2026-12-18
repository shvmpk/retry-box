package com.shvmpk.retrybox.api;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.observability.BrokerStatusProbe;
import com.shvmpk.retrybox.outbox.OutboxEvents;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import com.shvmpk.retrybox.support.RabbitTestSupport;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

class SystemStatusApiIntegrationTest {

    @Nested
    @SpringBootTest(
            properties = {
                "retrybox.worker.enabled=true",
                "retrybox.messaging.enabled=true",
                "retrybox.demo.enabled=false",
                "retrybox.status.cache-ttl=0s",
                "retrybox.tenants.allowed=demo",
                "retrybox.worker.concurrency=2",
                "retrybox.worker.queue-capacity=2",
                "retrybox.worker.shutdown-grace=3s",
                "retrybox.messaging.outbox-poll-interval=60s",
                "retrybox.messaging.consumer-retry-delay=500ms",
                "retrybox.messaging.consumer-max-retries=4",
                "spring.datasource.hikari.connection-timeout=1000",
                "spring.datasource.hikari.validation-timeout=500"
            })
    @AutoConfigureMockMvc
    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
    class MessagingEnabledStatus extends RabbitTestSupport {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private OutboxRepository outboxRepository;

        @Autowired
        private JsonCodec jsonCodec;

        @Autowired
        private BrokerStatusProbe brokerStatusProbe;

        @Autowired
        private DataSource dataSource;

        @Test
        void reportsAllDependenciesAndReadinessWhenUp() throws Exception {
            await(
                    "broker probe recovers",
                    () -> brokerStatusProbe
                            .inspect()
                            .map(s -> s.consumers() >= 1)
                            .orElse(false));

            Instant createdAt = Instant.now().minusSeconds(15);
            outboxRepository.append(OutboxEvents.jobReady(
                    UUID.randomUUID(),
                    JobType.EMAIL_NOTIFICATION.name(),
                    JobFixtures.TENANT,
                    createdAt,
                    createdAt,
                    "SUBMITTED",
                    jsonCodec));

            mockMvc.perform(get("/api/system/status"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.generatedAt").isString())
                    .andExpect(jsonPath("$.demoMode").value(false))
                    .andExpect(jsonPath("$.database").value("UP"))
                    .andExpect(jsonPath("$.outbox.available").value(true))
                    .andExpect(jsonPath("$.outbox.pending").value(greaterThanOrEqualTo(1)))
                    .andExpect(jsonPath("$.outbox.oldestPendingAgeSeconds").value(greaterThanOrEqualTo(14)))
                    .andExpect(jsonPath("$.broker.enabled").value(true))
                    .andExpect(jsonPath("$.broker.status").value("UP"))
                    .andExpect(jsonPath("$.broker.readyQueueDepth").isNumber())
                    .andExpect(jsonPath("$.broker.consumers").value(greaterThanOrEqualTo(1)))
                    .andExpect(jsonPath("$.broker.deadLetterDepth").isNumber())
                    .andExpect(jsonPath("$.worker.enabled").value(true))
                    .andExpect(jsonPath("$.worker.mode").value("MESSAGING"))
                    .andExpect(jsonPath("$.worker.running").value(true))
                    .andExpect(jsonPath("$.worker.acceptingWork").value(true))
                    .andExpect(jsonPath("$.worker.workerId").isString());

            mockMvc.perform(get("/actuator/health/readiness"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("UP"));

            mockMvc.perform(get("/actuator/health/liveness"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("UP"));
        }

        @Test
        void reportsBrokerDownWithoutFailingEndpointWhenRabbitIsStopped() throws Exception {
            stopBroker();
            try {
                mockMvc.perform(get("/api/system/status"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.database").value("UP"))
                        .andExpect(jsonPath("$.outbox.available").value(true))
                        .andExpect(jsonPath("$.broker.enabled").value(true))
                        .andExpect(jsonPath("$.broker.status").value("DOWN"))
                        .andExpect(jsonPath("$.broker.readyQueueDepth").value(nullValue()))
                        .andExpect(jsonPath("$.broker.consumers").value(nullValue()))
                        .andExpect(jsonPath("$.broker.deadLetterDepth").value(nullValue()));
            } finally {
                startBroker();
                await("broker probe recovers", () -> brokerStatusProbe.inspect().isPresent());
            }
        }

        @Test
        void reportsDatabaseDownAndReadinessUnavailableWhenPostgresIsStopped() throws Exception {
            stopDatabase();
            try {
                mockMvc.perform(get("/api/system/status"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.database").value("DOWN"))
                        .andExpect(jsonPath("$.outbox.available").value(false))
                        .andExpect(jsonPath("$.outbox.pending").value(nullValue()))
                        .andExpect(jsonPath("$.outbox.oldestPendingAgeSeconds").value(nullValue()));

                mockMvc.perform(get("/actuator/health/readiness"))
                        .andExpect(status().isServiceUnavailable())
                        .andExpect(jsonPath("$.status").value("DOWN"));

                mockMvc.perform(get("/actuator/health/liveness"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("UP"));
            } finally {
                startDatabase();
                await("database connections recover", this::databaseAcceptsConnections);
            }
        }

        private boolean databaseAcceptsConnections() {
            try (Connection connection = dataSource.getConnection()) {
                return connection.isValid(1);
            } catch (Exception exception) {
                return false;
            }
        }

        private static void await(String description, BooleanSupplier condition) {
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (System.nanoTime() < deadline) {
                if (condition.getAsBoolean()) {
                    return;
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    Assertions.fail("Interrupted while waiting for " + description);
                }
            }
            Assertions.fail("Timed out waiting for " + description);
        }
    }

    @Nested
    @SpringBootTest(
            properties = {
                "retrybox.worker.enabled=false",
                "retrybox.messaging.enabled=false",
                "retrybox.demo.enabled=false",
                "retrybox.status.cache-ttl=0s",
                "retrybox.tenants.allowed=demo"
            })
    @AutoConfigureMockMvc
    class DisabledBrokerAndWorkerStatus extends PostgresTestSupport {

        @Autowired
        private MockMvc mockMvc;

        @Test
        void reportsDisabledBrokerAndDisabledWorker() throws Exception {
            mockMvc.perform(get("/api/system/status"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.demoMode").value(false))
                    .andExpect(jsonPath("$.database").value("UP"))
                    .andExpect(jsonPath("$.outbox.available").value(true))
                    .andExpect(jsonPath("$.outbox.pending").value(0))
                    .andExpect(jsonPath("$.outbox.oldestPendingAgeSeconds").value(nullValue()))
                    .andExpect(jsonPath("$.broker.enabled").value(false))
                    .andExpect(jsonPath("$.broker.status").value("DISABLED"))
                    .andExpect(jsonPath("$.broker.readyQueueDepth").value(nullValue()))
                    .andExpect(jsonPath("$.broker.consumers").value(nullValue()))
                    .andExpect(jsonPath("$.broker.deadLetterDepth").value(nullValue()))
                    .andExpect(jsonPath("$.worker.enabled").value(false))
                    .andExpect(jsonPath("$.worker.mode").value("DISABLED"))
                    .andExpect(jsonPath("$.worker.running").value(false))
                    .andExpect(jsonPath("$.worker.acceptingWork").value(false))
                    .andExpect(jsonPath("$.worker.workerId").value(nullValue()));
        }
    }
}
