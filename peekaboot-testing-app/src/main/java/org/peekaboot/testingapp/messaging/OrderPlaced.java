package org.peekaboot.testingapp.messaging;

import java.util.List;
import org.peekaboot.testingapp.order.OrderPlacedEvent;
import org.peekaboot.testingapp.order.OrderedItem;

/** The {@link OrderTopics#ORDERS_PLACED} message: what fulfilment needs to know about a placed order. */
public record OrderPlaced(long orderId, String reference, long customerId, List<OrderedItem> items) {

    static OrderPlaced of(OrderPlacedEvent event) {

        return new OrderPlaced(event.orderId(), event.reference(), event.customerId(), event.items());
    }
}
