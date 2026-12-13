package com.shvmpk.retrybox.execution;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Bounded worker pool. A bounded queue prevents a traffic spike from turning into unbounded memory
 * growth; the dispatcher additionally claims no more database jobs than there are execution
 * permits, so the queue is a safety net rather than the normal path.
 *
 * <p>Threads are daemons so a handler that ignores interruption can never prevent JVM termination.
 * Its lease is left to expire and the job is recovered by the next runtime.
 */
@Component
public class WorkerPool implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(WorkerPool.class);
    private static final Duration FORCED_SHUTDOWN_WAIT = Duration.ofSeconds(5);

    private final ThreadPoolExecutor executor;
    private final RetryBoxProperties.Worker config;

    public WorkerPool(RetryBoxProperties properties) {
        this.config = properties.worker();
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "retrybox-worker-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            thread.setUncaughtExceptionHandler((failedThread, failure) ->
                    log.error("Uncaught failure on worker thread {}", failedThread.getName(), failure));
            return thread;
        };

        this.executor = new ThreadPoolExecutor(
                config.concurrency(),
                config.concurrency(),
                60,
                TimeUnit.SECONDS,
                queue(config),
                threadFactory,
                new ThreadPoolExecutor.AbortPolicy());
        this.executor.allowCoreThreadTimeOut(true);
    }

    private static BlockingQueue<Runnable> queue(RetryBoxProperties.Worker config) {
        // A zero-capacity setting means direct handoff: work is rejected rather than queued when
        // every worker thread is busy. ArrayBlockingQueue does not accept a zero capacity.
        if (config.queueCapacity() == 0) {
            return new SynchronousQueue<>();
        }
        return new ArrayBlockingQueue<>(config.queueCapacity());
    }

    public boolean submit(Runnable task) {
        try {
            executor.execute(task);
            return true;
        } catch (RejectedExecutionException exception) {
            return false;
        }
    }

    public int activeCount() {
        return executor.getActiveCount();
    }

    public int poolSize() {
        return executor.getPoolSize();
    }

    public int queuedTasks() {
        return executor.getQueue().size();
    }

    public void shutdownGracefully() {
        executor.shutdown();
        try {
            if (executor.awaitTermination(config.shutdownGrace().toMillis(), TimeUnit.MILLISECONDS)) {
                log.info("Worker pool drained within the shutdown grace period");
                return;
            }
            log.warn("Worker pool did not drain within {}; interrupting active handlers", config.shutdownGrace());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while awaiting worker pool termination");
        }
        executor.shutdownNow();
        try {
            executor.awaitTermination(FORCED_SHUTDOWN_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
