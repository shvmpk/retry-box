package com.shvmpk.retrybox.observability;

import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Collapses repeated database failures into state-change log entries so a sustained outage does not
 * produce one stack trace per scheduler tick.
 */
@Component
public class DatabaseAvailability {

    private static final Logger log = LoggerFactory.getLogger(DatabaseAvailability.class);

    private final AtomicBoolean available = new AtomicBoolean(true);

    public void recordSuccess() {
        if (available.compareAndSet(false, true)) {
            log.info("Database access restored; resuming job polling");
        }
    }

    public void recordFailure(Throwable failure) {
        if (available.compareAndSet(true, false)) {
            log.error("Database access failed; job polling will retry on the next cycle", failure);
        } else {
            log.debug("Database access is still unavailable", failure);
        }
    }
}
