package org.peekaboot.testingapp.messaging;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.peekaboot.testingapp.order.OrderPlacedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.json.JsonMapper;

/** Publishes a placed order to {@link OrderTopics#ORDERS_PLACED} once its transaction has committed. */
@Component
@ConditionalOnMessaging
public class OrderPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderPublisher.class);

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

    /** Best effort: an unreachable broker is logged and the order stands. Returns whether the broker acknowledged. */
    public boolean publish(OrderPlaced message) {

        String json = jsonMapper.writeValueAsString(message);
        try {
            // Waits for the broker, so a failed send shows on the order's own trace.
            kafkaTemplate
                    .send(OrderTopics.ORDERS_PLACED, message.reference(), json)
                    .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logFailure(message, e);
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            logFailure(message, e);
        }
        return false;
    }

    private static void logFailure(OrderPlaced message, Exception cause) {

        log.error("could not publish order {} to {}", message.reference(), OrderTopics.ORDERS_PLACED, cause);
    }
}
