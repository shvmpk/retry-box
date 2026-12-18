package com.shvmpk.retrybox.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class WorkerPoolTest {

    @Test
    void rejectsAdditionalWorkWhenTheQueueCapacityIsZero() throws Exception {
        WorkerPool pool = new WorkerPool(propertiesWithQueueCapacity(0));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean rejectedTaskRan = new AtomicBoolean(false);

        try {
            assertThat(pool.submit(() -> {
                        started.countDown();
                        await(release);
                    }))
                    .isTrue();
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

            assertThat(pool.submit(() -> rejectedTaskRan.set(true))).isFalse();

            release.countDown();
            pool.shutdownGracefully();

            assertThat(rejectedTaskRan).isFalse();
            assertThat(pool.activeCount()).isZero();
            assertThat(pool.queuedTasks()).isZero();
        } finally {
            release.countDown();
            pool.close();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the test latch");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the test latch", exception);
        }
    }

    private static RetryBoxProperties propertiesWithQueueCapacity(int queueCapacity) {
        RetryBoxProperties defaults = TestProperties.defaults();
        RetryBoxProperties.Worker worker = new RetryBoxProperties.Worker(
                true,
                1,
                queueCapacity,
                Duration.ofMillis(50),
                Duration.ofSeconds(5),
                Duration.ofMillis(500),
                Duration.ofSeconds(30),
                Duration.ofSeconds(3));
        return new RetryBoxProperties(
                worker,
                defaults.retry(),
                defaults.admission(),
                defaults.tenants(),
                defaults.recovery(),
                defaults.messaging(),
                defaults.demo(),
                defaults.status(),
                defaults.retention());
    }
}
