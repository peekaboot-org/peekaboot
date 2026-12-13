package org.peekaboot.testingapp.messaging;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.peekaboot.testingapp.order.OrderPlacedEvent;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.json.JsonMapper;

/** Publishes a placed order to {@link OrderTopics#ORDERS_PLACED} once its transaction has committed. */
@Component
@ConditionalOnMessaging
public class OrderPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;
    private final Duration sendTimeout;

    public OrderPublisher(
            KafkaTemplate<String, String> kafkaTemplate, JsonMapper jsonMapper, MessagingProperties properties) {

        this.kafkaTemplate = kafkaTemplate;
        this.jsonMapper = jsonMapper;
        this.sendTimeout = properties.sendTimeout();
    }

    @TransactionalEventListener
    public void onOrderPlaced(OrderPlacedEvent event) {

        publish(OrderPlaced.of(event));
    }

    public void publish(OrderPlaced message) {

        String json = jsonMapper.writeValueAsString(message);
        try {
            // Waits for the broker, so a failed send shows on the order's own trace.
            kafkaTemplate
                    .send(OrderTopics.ORDERS_PLACED, message.reference(), json)
                    .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted publishing order " + message.reference(), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("could not publish order " + message.reference(), e);
        }
    }
}
