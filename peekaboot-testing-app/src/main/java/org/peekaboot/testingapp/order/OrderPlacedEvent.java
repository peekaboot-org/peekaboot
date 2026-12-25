package org.peekaboot.testingapp.order;

import java.util.List;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.entity.OrderLine;

public record OrderPlacedEvent(long orderId, String reference, long customerId, List<OrderedItem> items) {

    static OrderPlacedEvent of(CustomerOrder order, List<OrderLine> lines) {

        return new OrderPlacedEvent(
                order.getId(),
                order.getReference(),
                order.getCustomerId(),
                lines.stream()
                        .map(line -> new OrderedItem(line.getSku(), line.getQuantity()))
                        .toList());
    }
}
