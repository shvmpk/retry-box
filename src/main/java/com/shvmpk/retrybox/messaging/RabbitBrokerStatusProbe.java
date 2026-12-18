package com.shvmpk.retrybox.messaging;

import com.shvmpk.retrybox.observability.BrokerStatusProbe;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "retrybox.messaging", name = "enabled", havingValue = "true")
public class RabbitBrokerStatusProbe implements BrokerStatusProbe {

    private static final Logger log = LoggerFactory.getLogger(RabbitBrokerStatusProbe.class);

    private final AmqpAdmin amqpAdmin;

    public RabbitBrokerStatusProbe(AmqpAdmin amqpAdmin) {
        this.amqpAdmin = amqpAdmin;
    }

    @Override
    public Optional<BrokerSnapshot> inspect() {
        try {
            QueueInformation ready = amqpAdmin.getQueueInfo(RabbitMessagingConfig.READY_QUEUE);
            if (ready == null) {
                return Optional.empty();
            }
            QueueInformation deadLetter = amqpAdmin.getQueueInfo(RabbitMessagingConfig.DEAD_LETTER_QUEUE);
            Long deadLetterDepth = deadLetter == null ? null : (long) deadLetter.getMessageCount();
            return Optional.of(new BrokerSnapshot(ready.getMessageCount(), ready.getConsumerCount(), deadLetterDepth));
        } catch (RuntimeException exception) {
            log.debug("Broker status probe failed", exception);
            return Optional.empty();
        }
    }
}
