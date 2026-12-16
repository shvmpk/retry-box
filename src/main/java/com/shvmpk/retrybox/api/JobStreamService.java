package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.JobChange;
import com.shvmpk.retrybox.job.JobChangeFeed;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Maintains the open server-sent event streams for job detail pages and fans out lifecycle changes
 * received from the shared change feed. The feed and heartbeat start lazily on the first
 * subscriber, so API-only and worker-only processes pay nothing until the console connects.
 */
@Service
public class JobStreamService {

    static final Duration STREAM_TIMEOUT = Duration.ofMinutes(30);
    private static final long HEARTBEAT_SECONDS = 20;

    private static final Logger log = LoggerFactory.getLogger(JobStreamService.class);

    private final JobChangeFeed changeFeed;
    private final Map<StreamKey, Set<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final AtomicBoolean started = new AtomicBoolean();
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "retrybox-job-stream-heartbeat");
        thread.setDaemon(true);
        return thread;
    });

    public JobStreamService(JobChangeFeed changeFeed) {
        this.changeFeed = changeFeed;
    }

    public SseEmitter subscribe(String tenantId, UUID jobId) {
        ensureStarted();

        StreamKey key = new StreamKey(tenantId, jobId);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT.toMillis());
        Set<SseEmitter> emitters = subscribers.computeIfAbsent(key, ignored -> ConcurrentHashMap.newKeySet());
        emitters.add(emitter);

        Runnable remove = () -> remove(key, emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(error -> remove(key, emitter));

        try {
            emitter.send(SseEmitter.event()
                    .name("ready")
                    .data(Map.of("jobId", jobId.toString()), MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException exception) {
            remove.run();
            emitter.completeWithError(exception);
        }
        return emitter;
    }

    private void ensureStarted() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        changeFeed.subscribe(this::onChange);
        heartbeat.scheduleAtFixedRate(this::sendHeartbeats, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
    }

    private void onChange(JobChange change) {
        Set<SseEmitter> emitters = subscribers.get(new StreamKey(change.tenantId(), change.jobId()));
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        JobStreamEventResponse event = JobStreamEventResponse.from(change);
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name("job-change")
                        .id(Long.toString(change.eventId()))
                        .data(event, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException exception) {
                remove(new StreamKey(change.tenantId(), change.jobId()), emitter);
                log.debug("Dropped a closed job stream for job {}", change.jobId());
            }
        }
    }

    private void sendHeartbeats() {
        subscribers.forEach((key, emitters) -> {
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                } catch (IOException | IllegalStateException exception) {
                    remove(key, emitter);
                }
            }
        });
    }

    private void remove(StreamKey key, SseEmitter emitter) {
        Set<SseEmitter> emitters = subscribers.get(key);
        if (emitters == null) {
            return;
        }
        emitters.remove(emitter);
        if (emitters.isEmpty()) {
            subscribers.remove(key, emitters);
        }
    }

    @PreDestroy
    void close() {
        heartbeat.shutdownNow();
        subscribers.values().forEach(emitters -> emitters.forEach(SseEmitter::complete));
        subscribers.clear();
    }

    private record StreamKey(String tenantId, UUID jobId) {}
}
