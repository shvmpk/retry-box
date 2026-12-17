package com.shvmpk.retrybox.support;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;

public final class TestProperties {

    private TestProperties() {}

    public static RetryBoxProperties defaults() {
        return new RetryBoxProperties(
                new RetryBoxProperties.Worker(
                        false,
                        4,
                        4,
                        Duration.ofMillis(100),
                        Duration.ofSeconds(30),
                        Duration.ofSeconds(10),
                        Duration.ofMinutes(10),
                        Duration.ofSeconds(30)),
                new RetryBoxProperties.Retry(
                        5, 20, Duration.ofSeconds(2), Duration.ofMinutes(5), 2.0, 0.2, 3, Map.of()),
                new RetryBoxProperties.Admission(65536, 10000, 100),
                new RetryBoxProperties.Tenants(List.of("tenant-a", "tenant-b", "demo")),
                new RetryBoxProperties.Recovery(Duration.ofSeconds(10), Duration.ofSeconds(2), 50),
                new RetryBoxProperties.Messaging(
                        false,
                        Duration.ofMillis(500),
                        50,
                        Duration.ofSeconds(30),
                        Duration.ofSeconds(5),
                        Duration.ofSeconds(1),
                        Duration.ofMinutes(1),
                        16,
                        Duration.ofSeconds(5),
                        120),
                new RetryBoxProperties.Demo(false, "demo"));
    }

    public static RetryBoxProperties withRetry(RetryBoxProperties.Retry retry) {
        RetryBoxProperties base = defaults();
        return new RetryBoxProperties(
                base.worker(),
                retry,
                base.admission(),
                base.tenants(),
                base.recovery(),
                base.messaging(),
                base.demo());
    }

    public static RetryBoxProperties withDemo(RetryBoxProperties.Demo demo) {
        RetryBoxProperties base = defaults();
        return new RetryBoxProperties(
                base.worker(),
                base.retry(),
                base.admission(),
                base.tenants(),
                base.recovery(),
                base.messaging(),
                demo);
    }
}
