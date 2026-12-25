package org.peekaboot.testingapp.messaging;

import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.order.OrderedItem;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Fulfils a placed order off the broker: reads it back and mails the customer its confirmation. */
@Component
@ConditionalOnMessaging
public class FulfilmentListener {

    private static final Logger log = LoggerFactory.getLogger(FulfilmentListener.class);

    private final OrderRepository orderRepository;
    private final ConfirmationMailer confirmationMailer;

    public FulfilmentListener(OrderRepository orderRepository, ConfirmationMailer confirmationMailer) {

        this.orderRepository = orderRepository;
        this.confirmationMailer = confirmationMailer;
    }

    @KafkaListener(id = "fulfilment", topics = OrderTopics.ORDERS_PLACED, groupId = "fulfilment")
    public void onOrderPlaced(OrderPlaced message) {

        CustomerOrder order = orderRepository
                .findById(message.orderId())
                .orElseThrow(() -> new UnknownOrderException(message.orderId()));
        log.info("fulfilling order {}: {}", order.getReference(), OrderedItem.describe(message.items()));
        confirmationMailer.sendConfirmation(message);
    }
}
