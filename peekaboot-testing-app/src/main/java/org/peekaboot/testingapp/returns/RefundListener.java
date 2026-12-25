package org.peekaboot.testingapp.returns;

import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.entity.ReturnRequest;
import org.peekaboot.testingapp.messaging.ConditionalOnMessaging;
import org.peekaboot.testingapp.messaging.OrderTopics;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.peekaboot.testingapp.repository.ReturnRequestRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Refunds a return off the broker, after the customer has the confirmation. The return scenario shows a
 * refund failing there: order PK-1003 was never paid, so every attempt fails and the message is dead-lettered.
 */
@Component
@ConditionalOnMessaging
class RefundListener {

    private static final Logger log = LoggerFactory.getLogger(RefundListener.class);

    private final OrderRepository orderRepository;
    private final ReturnRequestRepository returnRequestRepository;

    RefundListener(OrderRepository orderRepository, ReturnRequestRepository returnRequestRepository) {

        this.orderRepository = orderRepository;
        this.returnRequestRepository = returnRequestRepository;
    }

    @KafkaListener(id = "refunds", topics = OrderTopics.RETURNS_REQUESTED, groupId = "refunds")
    void onReturnRequested(ReturnRequested message) {

        log.info("refunding order {}", message.orderReference());
        CustomerOrder order =
                orderRepository.findByReference(message.orderReference()).orElseThrow();
        if (order.getPaymentReference() == null) {
            throw new MissingPaymentReferenceException(order.getReference());
        }
        // The demo's reset restarts the ids, so a late message can name another order's return.
        ReturnRequest request = returnRequestRepository
                .findById(message.returnId())
                .filter(found -> found.getOrderId().equals(order.getId()))
                .orElseThrow();
        request.setStatus("REFUNDED");
        returnRequestRepository.save(request);
        log.info("refunded order {} to payment {}", order.getReference(), order.getPaymentReference());
    }
}
