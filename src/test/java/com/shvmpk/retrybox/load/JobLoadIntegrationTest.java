package com.shvmpk.retrybox.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.shvmpk.retrybox.api.ApiHeaders;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/**
 * Load-style acceptance test: a concurrent HTTP burst must be admitted, persisted, and executed
 * exactly once by the bounded worker pool. The assertion is correctness under load rather than a
 * wall-clock throughput target, which keeps the test stable on shared CI hosts.
 */
@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=true",
            "retrybox.messaging.enabled=false",
            "retrybox.worker.concurrency=4",
            "retrybox.worker.queue-capacity=4",
            "retrybox.worker.poll-interval=50ms",
            "retrybox.worker.lease-duration=5s",
            "retrybox.worker.heartbeat-interval=500ms",
            "retrybox.worker.max-execution-time=30s",
            "retrybox.worker.shutdown-grace=5s",
            "retrybox.recovery.sweep-interval=200ms",
            "retrybox.recovery.retry-sweep-interval=100ms"
        })
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class JobLoadIntegrationTest extends PostgresTestSupport {

    private static final Logger log = LoggerFactory.getLogger(JobLoadIntegrationTest.class);
    private static final int JOB_COUNT = 200;
    private static final int CONCURRENT_CLIENTS = 50;
    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(90);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JobRepository repository;

    @Test
    void executesAConcurrentSubmissionBurstExactlyOnce() throws Exception {
        long startedAt = System.nanoTime();
        Set<UUID> jobIds = submitBurst();

        assertThat(jobIds).hasSize(JOB_COUNT);
        await("all jobs complete", () -> repository.countByStatus(JobStatus.COMPLETED) == JOB_COUNT);

        assertThat(repository.countByStatus(JobStatus.PENDING)).isZero();
        assertThat(repository.countByStatus(JobStatus.DEAD)).isZero();
        for (UUID jobId : jobIds) {
            assertThat(repository.findAttempts(jobId)).hasSize(1);
        }

        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);
        log.info(
                "Load burst completed jobs={} concurrentClients={} elapsed={} jobsPerSecond={}",
                JOB_COUNT,
                CONCURRENT_CLIENTS,
                elapsed,
                String.format("%.1f", JOB_COUNT / Math.max(elapsed.toMillis() / 1000.0, 0.001)));
    }

    private Set<UUID> submitBurst() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(CONCURRENT_CLIENTS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<UUID>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < JOB_COUNT; index++) {
                int position = index;
                futures.add(executor.submit(() -> {
                    start.await();
                    return submit(position);
                }));
            }
            start.countDown();

            Set<UUID> ids = ConcurrentHashMap.newKeySet();
            for (Future<UUID> future : futures) {
                ids.add(future.get(60, TimeUnit.SECONDS));
            }
            return ids;
        } finally {
            executor.shutdownNow();
        }
    }

    private UUID submit(int index) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/jobs")
                        .header(ApiHeaders.TENANT_ID, JobFixtures.TENANT)
                        .header(ApiHeaders.IDEMPOTENCY_KEY, "load-" + index)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "type": "EMAIL_NOTIFICATION",
                                  "payload": {"recipient": "user%d@example.com", "subject": "Load test"}
                                }
                                """.formatted(index)))
                .andExpect(status().isAccepted())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .get("id")
                .asString());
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
