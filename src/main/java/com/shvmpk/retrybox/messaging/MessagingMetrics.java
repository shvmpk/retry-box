package com.shvmpk.retrybox.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class MessagingMetrics {

    private final MeterRegistry registry;

    public MessagingMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void outboxPublished() {
        counter("retrybox.outbox.published").increment();
    }

    public void outboxPublishFailed() {
        counter("retrybox.outbox.publish.failures").increment();
    }

    public void notificationConsumed() {
        counter("retrybox.messaging.notifications.consumed").increment();
    }

    public void duplicateNotification() {
        counter("retrybox.messaging.notifications.duplicate").increment();
    }

    public void notificationRetried() {
        counter("retrybox.messaging.notifications.retried").increment();
    }

    public void notificationDeadLettered() {
        counter("retrybox.messaging.notifications.dead_lettered").increment();
    }

    public void poisonMessage() {
        counter("retrybox.messaging.notifications.poison").increment();
    }

    private Counter counter(String name) {
        return Counter.builder(name).register(registry);
    }
}
