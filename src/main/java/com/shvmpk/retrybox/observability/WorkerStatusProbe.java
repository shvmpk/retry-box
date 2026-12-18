package com.shvmpk.retrybox.observability;

/**
 * Exposes local worker runtime state without leaking execution-layer types into observability or API
 * controllers.
 */
public interface WorkerStatusProbe {

    boolean isWorkerRunning();

    boolean isAcceptingWork();
}
