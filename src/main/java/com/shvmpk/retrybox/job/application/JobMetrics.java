package com.shvmpk.retrybox.job.application;

import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Central metric definitions for the job engine. Tag values are deliberately bounded to enums so
 * tenant ids and other unbounded labels never become metric dimensions.
 */
@Component
public class JobMetrics {

    private static final String SUBMITTED = "retrybox.jobs.submitted";
    private static final String CLAIMED = "retrybox.jobs.claimed";
    private static final String ATTEMPTS = "retrybox.jobs.attempts";
    private static final String TRANSITIONS = "retrybox.jobs.transitions";
    private static final String EXECUTION_DURATION = "retrybox.jobs.execution.duration";
    private static final String RETRIES_SCHEDULED = "retrybox.jobs.retries.scheduled";
    private static final String RETRIES_PROMOTED = "retrybox.jobs.retries.promoted";
    private static final String DEAD = "retrybox.jobs.dead";
    private static final String LEASES_EXPIRED = "retrybox.jobs.leases.expired";
    private static final String LEASES_LOST = "retrybox.jobs.leases.lost";
    private static final String STALE_RESULTS = "retrybox.jobs.stale.results";
    private static final String DEADLINE_EXCEEDED = "retrybox.jobs.execution.deadline.exceeded";
    private static final String CLAIM_REJECTED = "retrybox.jobs.claims.rejected";
    private static final String IDEMPOTENT_REPLAYS = "retrybox.jobs.idempotency.replays";
    private static final String IDEMPOTENCY_CONFLICTS = "retrybox.jobs.idempotency.conflicts";
    private static final String SUBMISSIONS_REJECTED = "retrybox.jobs.submissions.rejected";

    private final MeterRegistry registry;

    public JobMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void jobSubmitted(JobType type) {
        counter(SUBMITTED, "type", type.name()).increment();
    }

    public void jobClaimed(JobType type) {
        counter(CLAIMED, "type", type.name()).increment();
    }

    public void attemptFinished(JobType type, JobStatus nextStatus, AttemptOutcome outcome, Duration duration) {
        counter(ATTEMPTS, "type", type.name(), "outcome", outcome.name()).increment();
        counter(TRANSITIONS, "status", nextStatus.name()).increment();
        Timer.builder(EXECUTION_DURATION)
                .tag("type", type.name())
                .tag("outcome", outcome.name())
                .register(registry)
                .record(duration);
        if (nextStatus == JobStatus.RETRY_WAIT) {
            counter(RETRIES_SCHEDULED, "type", type.name()).increment();
        }
        if (nextStatus == JobStatus.DEAD) {
            counter(DEAD, "type", type.name()).increment();
        }
    }

    public void retryPromoted(JobType type) {
        counter(RETRIES_PROMOTED, "type", type.name()).increment();
    }

    public void leaseExpired(JobStatus nextStatus) {
        counter(LEASES_EXPIRED, "next_status", nextStatus.name()).increment();
    }

    public void leaseLost() {
        counter(LEASES_LOST).increment();
    }

    public void staleResultRejected() {
        counter(STALE_RESULTS).increment();
    }

    public void executionDeadlineExceeded() {
        counter(DEADLINE_EXCEEDED).increment();
    }

    public void claimRejected() {
        counter(CLAIM_REJECTED).increment();
    }

    public void idempotentReplay() {
        counter(IDEMPOTENT_REPLAYS).increment();
    }

    public void idempotencyConflict() {
        counter(IDEMPOTENCY_CONFLICTS).increment();
    }

    public void submissionRejected() {
        counter(SUBMISSIONS_REJECTED).increment();
    }

    private Counter counter(String name, String... tags) {
        return Counter.builder(name).tags(tags).register(registry);
    }
}
