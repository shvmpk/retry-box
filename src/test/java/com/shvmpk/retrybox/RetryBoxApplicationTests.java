package com.shvmpk.retrybox;

import static org.assertj.core.api.Assertions.assertThat;

import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"retrybox.worker.enabled=false", "retrybox.messaging.enabled=false"})
class RetryBoxApplicationTests extends PostgresTestSupport {

    @Autowired
    private JobRepository jobRepository;

    @Test
    void contextLoadsWithMigratedSchema() {
        assertThat(jobRepository.countByStatus(JobStatus.PENDING)).isZero();
    }
}
