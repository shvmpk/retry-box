package com.shvmpk.retrybox.retry;

import static org.assertj.core.api.Assertions.assertThat;

import com.shvmpk.retrybox.execution.JobHandlerNotFoundException;
import com.shvmpk.retrybox.job.domain.JobType;
import org.junit.jupiter.api.Test;

class FailureClassifierTest {

    private final FailureClassifier classifier = new FailureClassifier();

    @Test
    void treatsExplicitPermanentFailuresAndBadPayloadsAsPermanent() {
        assertThat(classifier.classify(new PermanentJobException("invalid"))).isEqualTo(FailureType.PERMANENT);
        assertThat(classifier.classify(new IllegalArgumentException("bad payload")))
                .isEqualTo(FailureType.PERMANENT);
        assertThat(classifier.classify(new JobHandlerNotFoundException(JobType.EMAIL_NOTIFICATION)))
                .isEqualTo(FailureType.PERMANENT);
    }

    @Test
    void treatsInfrastructureFailuresAsTransientByDefault() {
        assertThat(classifier.classify(new RuntimeException("connection reset")))
                .isEqualTo(FailureType.TRANSIENT);
        assertThat(classifier.classify(new RetryableJobException("provider unavailable")))
                .isEqualTo(FailureType.TRANSIENT);
    }
}
