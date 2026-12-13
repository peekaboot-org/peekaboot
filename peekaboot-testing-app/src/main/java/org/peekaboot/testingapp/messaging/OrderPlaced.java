package org.peekaboot.testingapp.messaging;

import org.peekaboot.testingapp.order.OrderPlacedEvent;

/** The {@link OrderTopics#ORDERS_PLACED} message: what fulfilment needs to know about a placed order. */
public record OrderPlaced(long orderId, String reference, long customerId, String sku, int quantity) {

    static OrderPlaced of(OrderPlacedEvent event) {

        return new OrderPlaced(event.orderId(), event.reference(), event.customerId(), event.sku(), event.quantity());
    }
}
