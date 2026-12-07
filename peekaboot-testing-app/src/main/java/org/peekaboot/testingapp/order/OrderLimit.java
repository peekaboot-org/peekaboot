package org.peekaboot.testingapp.order;

import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** The cap on how many orders the database holds, so visitors cannot grow the orders page's N+1 without bound. */
@Component
public class OrderLimit {

    private final OrderRepository orderRepository;

    private final Integer limit;

    public OrderLimit(OrderRepository orderRepository, @Value("${app.orders.limit:#{null}}") Integer limit) {

        this.orderRepository = orderRepository;
        this.limit = limit;
    }

    /** The order that brings the count to the limit is the last one placed. */
    public void checkRoomForAnotherOrder() {

        if (limit != null && orderRepository.count() >= limit) {
            throw new OrderLimitReachedException(limit);
        }
    }
}
