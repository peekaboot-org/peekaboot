package org.peekaboot.testingapp.returns;

import org.peekaboot.testingapp.messaging.BrokerSender;
import org.peekaboot.testingapp.messaging.ConditionalOnMessaging;
import org.peekaboot.testingapp.messaging.OrderTopics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** Publishes a return to {@link OrderTopics#RETURNS_REQUESTED} once it is committed. */
@Component
@ConditionalOnMessaging
class ReturnPublisher {

    private static final Logger log = LoggerFactory.getLogger(ReturnPublisher.class);

    private final BrokerSender brokerSender;

    ReturnPublisher(BrokerSender brokerSender) {

        this.brokerSender = brokerSender;
    }

    /** Best effort: an unreachable broker is logged and the return stands. */
    @TransactionalEventListener
    void onReturnRequested(ReturnRequested event) {

        brokerSender
                .send(OrderTopics.RETURNS_REQUESTED, event.orderReference(), event)
                .ifPresentOrElse(
                        failure -> log.error(
                                "could not publish the return of order {} to {}",
                                event.orderReference(),
                                OrderTopics.RETURNS_REQUESTED,
                                failure),
                        () -> log.info("refund of order {} queued", event.orderReference()));
    }
}
