package com.shvmpk.retrybox.execution;

import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;

/**
 * Shared runtime state for the execution engine.
 *
 * <p>The dispatcher consults this state before claiming work, and the executor consults it when a
 * running handler is interrupted. Keeping the state in a dedicated component avoids a dependency
 * cycle between the lifecycle owner and the executor.
 */
@Component
public class WorkerState {

    private final AtomicBoolean acceptingWork = new AtomicBoolean(false);
    private final AtomicBoolean stopping = new AtomicBoolean(false);

    public boolean isAcceptingWork() {
        return acceptingWork.get();
    }

    public boolean isStopping() {
        return stopping.get();
    }

    void start() {
        stopping.set(false);
        acceptingWork.set(true);
    }

    void stopAcceptingWork() {
        acceptingWork.set(false);
    }

    void beginStopping() {
        acceptingWork.set(false);
        stopping.set(true);
    }
}
