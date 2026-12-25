package org.peekaboot.testingapp.messaging;

import java.util.Optional;
import org.peekaboot.testingapp.order.OrderPlacedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** Publishes a placed order to {@link OrderTopics#ORDERS_PLACED} once its transaction has committed. */
@Component
@ConditionalOnMessaging
public class OrderPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderPublisher.class);

    private final BrokerSender brokerSender;

    public OrderPublisher(BrokerSender brokerSender) {

        this.brokerSender = brokerSender;
    }

    @TransactionalEventListener
    public void onOrderPlaced(OrderPlacedEvent event) {

        publish(OrderPlaced.of(event));
    }

    /** Best effort: an unreachable broker is logged and the order stands. Returns whether the broker acknowledged. */
    public boolean publish(OrderPlaced message) {

        Optional<Exception> failure = brokerSender.send(OrderTopics.ORDERS_PLACED, message.reference(), message);
        failure.ifPresent(cause ->
                log.error("could not publish order {} to {}", message.reference(), OrderTopics.ORDERS_PLACED, cause));
        return failure.isEmpty();
    }
}
