package com.shvmpk.retrybox.execution;

import com.shvmpk.retrybox.job.domain.JobType;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Maps job types to exactly one handler.
 *
 * <p>Handler coverage is intentionally not required at startup. That allows a deployment to stop
 * registering a handler for a retired type while previously persisted jobs are still drained. Such
 * jobs fail permanently at execution time instead of preventing the application from starting.
 */
@Component
public class JobHandlerRegistry {

    private static final Logger log = LoggerFactory.getLogger(JobHandlerRegistry.class);

    private final Map<JobType, JobHandler> handlers;

    public JobHandlerRegistry(List<JobHandler> discoveredHandlers) {
        Map<JobType, JobHandler> registered = new EnumMap<>(JobType.class);
        for (JobHandler handler : discoveredHandlers) {
            JobHandler previous = registered.putIfAbsent(handler.type(), handler);
            if (previous != null) {
                throw new IllegalStateException("Multiple job handlers registered for " + handler.type() + ": "
                        + previous.getClass().getName() + " and "
                        + handler.getClass().getName());
            }
        }
        this.handlers = Collections.unmodifiableMap(registered);
        this.handlers.forEach((type, handler) -> log.info(
                "Registered job handler type={} handler={}",
                type,
                handler.getClass().getSimpleName()));
    }

    public Optional<JobHandler> find(JobType type) {
        return Optional.ofNullable(handlers.get(type));
    }

    public JobHandler require(JobType type) {
        JobHandler handler = handlers.get(type);
        if (handler == null) {
            throw new JobHandlerNotFoundException(type);
        }
        return handler;
    }

    public Map<JobType, JobHandler> handlers() {
        return handlers;
    }
}
