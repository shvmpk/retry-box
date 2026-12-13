package com.shvmpk.retrybox.observability;

import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.JobStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Registers point-in-time job inventory metrics. Gauges read the authoritative database state when
 * scraped, so values remain correct across restarts and multiple runtime instances.
 *
 * <p>For very large deployments this can be replaced with a periodically refreshed snapshot to
 * protect the database from high scrape rates.
 */
@Component
public class JobInventoryMetrics {

    public JobInventoryMetrics(MeterRegistry registry, JobRepository repository, Clock clock) {
        for (JobStatus status : JobStatus.values()) {
            Gauge.builder("retrybox.jobs.inventory", repository, r -> (double) r.countByStatus(status))
                    .description("Current number of jobs in a given lifecycle state")
                    .tag("status", status.name())
                    .register(registry);
        }

        Gauge.builder(
                        "retrybox.jobs.oldest.pending.age.seconds",
                        repository,
                        r -> r.oldestPendingCreatedAt()
                                .map(createdAt -> (double) Duration.between(createdAt, clock.instant())
                                        .toSeconds())
                                .orElse(0.0))
                .description("Age of the oldest job waiting to be executed")
                .register(registry);
    }
}
