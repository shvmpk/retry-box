package com.shvmpk.retrybox.demo;

import static org.assertj.core.api.Assertions.assertThat;

import com.shvmpk.retrybox.job.JobFilter;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;

@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=false",
            "retrybox.messaging.enabled=false",
            "retrybox.tenants.allowed=demo",
            "retrybox.demo.enabled=true",
            "retrybox.demo.tenant=demo"
        })
class DemoDataSeederIntegrationTest extends PostgresTestSupport {

    @Autowired
    private DemoDataSeeder seeder;

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private JsonCodec jsonCodec;

    @Autowired
    private Clock clock;

    @Test
    void seedsScenarioSetThroughJobServiceAndReplaysWithoutDuplicates() {
        DemoDataSeeder.SeedSummary first = seeder.seed();

        assertThat(first.tenant()).isEqualTo("demo");
        assertThat(first.totalScenarios()).isEqualTo(9);
        assertThat(first.created()).isEqualTo(9);
        assertThat(first.replayed()).isZero();
        assertThat(first.cancellationsApplied()).isEqualTo(1);

        var page = jobService.list("demo", null, null, 0, 50);
        assertThat(page.totalElements()).isEqualTo(9);
        Set<UUID> firstIds = page.items().stream().map(Job::id).collect(Collectors.toSet());
        assertThat(firstIds).hasSize(9);
        assertThat(outboxRepository.countPending()).isEqualTo(9);

        assertThat(page.items())
                .filteredOn(job -> job.status() == JobStatus.CANCELLED)
                .hasSize(1)
                .allSatisfy(job -> assertThat(job.type()).isEqualTo(JobType.EMAIL_NOTIFICATION));

        assertThat(page.items())
                .anySatisfy(job -> {
                    assertThat(job.type()).isEqualTo(JobType.FILE_PROCESSING);
                    assertThat(job.maxAttempts()).isEqualTo(1);
                    assertThat(demoField(job, "failFirstAttempts").asInt()).isEqualTo(1);
                });
        assertThat(page.items())
                .anySatisfy(job -> {
                    assertThat(job.type()).isEqualTo(JobType.FILE_PROCESSING);
                    assertThat(demoField(job, "durationMs").asLong()).isEqualTo(420000);
                });
        assertThat(page.items())
                .anySatisfy(job -> {
                    assertThat(job.type()).isEqualTo(JobType.REPORT_GENERATION);
                    assertThat(demoField(job, "failFirstAttempts").asInt()).isEqualTo(1);
                    assertThat(demoField(job, "durationMs").asLong()).isEqualTo(250);
                });

        Instant now = clock.instant();
        assertThat(page.items())
                .filteredOn(job -> job.nextExecutionAt().isAfter(now))
                .hasSize(2)
                .allSatisfy(job -> assertThat(job.status()).isEqualTo(JobStatus.PENDING));

        DemoDataSeeder.SeedSummary second = seeder.seed();

        assertThat(second.created()).isZero();
        assertThat(second.replayed()).isEqualTo(9);
        assertThat(second.cancellationsApplied()).isZero();
        assertThat(jobService.list("demo", null, null, 0, 50).totalElements()).isEqualTo(9);
        assertThat(outboxRepository.countPending()).isEqualTo(9);
        assertThat(jobRepository
                        .findPage(new JobFilter("demo", null, null, 0, 50))
                        .items())
                .extracting(Job::id)
                .containsExactlyInAnyOrderElementsOf(firstIds);
    }

    private JsonNode demoField(Job job, String field) {
        JsonNode payload = jsonCodec.readTree(job.payload());
        return payload.path("demo").path(field);
    }
}
