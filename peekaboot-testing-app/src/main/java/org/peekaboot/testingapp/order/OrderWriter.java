package org.peekaboot.testingapp.order;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.entity.OrderLine;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** Writes an order with its lines and announces it, for every way of placing one, in the caller's transaction. */
@Component
class OrderWriter {

    private static final Logger log = LoggerFactory.getLogger(OrderWriter.class);
    private static final String ORDERS_PLACED = "testingapp.orders.placed";

    private final OrderRepository orderRepository;
    private final OrderLineRepository orderLineRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final MeterRegistry meterRegistry;

    OrderWriter(
            OrderRepository orderRepository,
            OrderLineRepository orderLineRepository,
            ApplicationEventPublisher eventPublisher,
            MeterRegistry meterRegistry) {

        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.eventPublisher = eventPublisher;
        this.meterRegistry = meterRegistry;
        // Registered up front, so the Overview tile reads 0 rather than nothing before the first order.
        meterRegistry.counter(ORDERS_PLACED);
    }

    CustomerOrder write(long customerId, List<OrderLine> lines) {

        CustomerOrder order = new CustomerOrder();
        order.setReference(newReference());
        order.setCustomerId(customerId);
        order.setStatus("PLACED");
        order.setPlacedAt(Instant.now());
        CustomerOrder saved = orderRepository.save(order);

        for (OrderLine line : lines) {
            line.setOrderId(saved.getId());
            orderLineRepository.save(line);
        }
        return saved;
    }

    void announce(CustomerOrder order, List<OrderLine> lines) {

        log.info("placed order {} for customer {}", order.getReference(), order.getCustomerId());
        meterRegistry.counter(ORDERS_PLACED).increment();
        eventPublisher.publishEvent(OrderPlacedEvent.of(order, lines));
    }

    /** Sixteen hex digits of a random UUID: unique across concurrent orders and within the 32-character column. */
    private static String newReference() {
        return "PK-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
