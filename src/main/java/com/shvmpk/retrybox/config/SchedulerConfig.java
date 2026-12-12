package com.shvmpk.retrybox.config;

import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SchedulerConfig {

    /**
     * Shared scheduled executor for polling, recovery sweeps, retry promotion, and lease
     * heartbeats. The pool is sized above worker concurrency so a slow database call in a
     * maintenance task cannot delay lease renewal for every active job.
     */
    @Bean(destroyMethod = "shutdown")
    public ScheduledThreadPoolExecutor retryBoxScheduler(RetryBoxProperties properties) {
        int poolSize = Math.max(4, properties.worker().concurrency() + 3);
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "retrybox-scheduler-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(poolSize, threadFactory);
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        return executor;
    }
}
