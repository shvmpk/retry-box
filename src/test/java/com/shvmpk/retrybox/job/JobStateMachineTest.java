package com.shvmpk.retrybox.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shvmpk.retrybox.job.domain.InvalidJobStateException;
import com.shvmpk.retrybox.job.domain.JobStateMachine;
import com.shvmpk.retrybox.job.domain.JobStatus;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class JobStateMachineTest {

    @Test
    void permitsOnlyDocumentedTransitions() {
        Map<JobStatus, Set<JobStatus>> expected = Map.of(
                JobStatus.PENDING, EnumSet.of(JobStatus.RUNNING, JobStatus.CANCELLED),
                JobStatus.RUNNING,
                        EnumSet.of(JobStatus.COMPLETED, JobStatus.RETRY_WAIT, JobStatus.DEAD, JobStatus.CANCELLED),
                JobStatus.RETRY_WAIT, EnumSet.of(JobStatus.PENDING, JobStatus.CANCELLED),
                JobStatus.DEAD, EnumSet.of(JobStatus.PENDING),
                JobStatus.COMPLETED, Set.of(),
                JobStatus.CANCELLED, Set.of());

        expected.forEach((from, targets) -> {
            assertThat(JobStateMachine.allowedTargets(from)).isEqualTo(targets);
            for (JobStatus target : JobStatus.values()) {
                assertThat(JobStateMachine.isAllowed(from, target))
                        .as("%s -> %s", from, target)
                        .isEqualTo(targets.contains(target));
            }
        });
    }

    @Test
    void rejectsInvalidTransitionWithBothStates() {
        assertThatThrownBy(() -> JobStateMachine.assertTransition(JobStatus.COMPLETED, JobStatus.PENDING))
                .isInstanceOf(InvalidJobStateException.class)
                .hasMessageContaining("COMPLETED")
                .hasMessageContaining("PENDING");
    }

    @Test
    void terminalStatesAreNotActive() {
        assertThat(JobStatus.COMPLETED.isTerminal()).isTrue();
        assertThat(JobStatus.DEAD.isTerminal()).isTrue();
        assertThat(JobStatus.CANCELLED.isTerminal()).isTrue();
        assertThat(JobStatus.RUNNING.isTerminal()).isFalse();
        assertThat(JobStatus.RETRY_WAIT.isActive()).isTrue();
    }
}
