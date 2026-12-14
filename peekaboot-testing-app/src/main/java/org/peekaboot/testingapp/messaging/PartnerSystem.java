package org.peekaboot.testingapp.messaging;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.stereotype.Component;

/**
 * Stands for a partner's system that carries no tracing: its records reach {@link OrderTopics#PARTNER_ORDERS}
 * without trace headers. Its template is its own and no bean, so Boot's observed template stays the app's.
 */
@Component
@ConditionalOnMessaging
public class PartnerSystem {

    private final KafkaTemplate<String, String> untracedTemplate;

    public PartnerSystem(ProducerFactory<String, String> producerFactory) {

        this.untracedTemplate = new KafkaTemplate<>(producerFactory);
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    public void send(String runKey, String payload) {

        // Fire and forget, the way a partner sends: the template's producer listener logs a failed send.
        untracedTemplate.send(OrderTopics.PARTNER_ORDERS, runKey, payload);
    }
}
