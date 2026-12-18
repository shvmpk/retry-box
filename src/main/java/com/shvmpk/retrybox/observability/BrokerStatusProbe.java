package com.shvmpk.retrybox.observability;

import java.util.Optional;

/**
 * Probes broker queue state when messaging is enabled.
 */
public interface BrokerStatusProbe {

    Optional<BrokerSnapshot> inspect();

    record BrokerSnapshot(long readyQueueDepth, int consumers, Long deadLetterDepth) {}
}
