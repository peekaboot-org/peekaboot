package org.peekaboot.testingapp.returns;

import java.time.Instant;
import java.util.Optional;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.entity.ReturnRequest;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.peekaboot.testingapp.repository.ReturnRequestRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Takes a return in and leaves its refund to whoever listens for {@link ReturnRequested}. */
@Service
public class ReturnService {

    private static final Logger log = LoggerFactory.getLogger(ReturnService.class);

    private final OrderRepository orderRepository;
    private final ReturnRequestRepository returnRequestRepository;
    private final ApplicationEventPublisher events;

    public ReturnService(
            OrderRepository orderRepository,
            ReturnRequestRepository returnRequestRepository,
            ApplicationEventPublisher events) {

        this.orderRepository = orderRepository;
        this.returnRequestRepository = returnRequestRepository;
        this.events = events;
    }

    /** Returns the new return's id, or nothing when there is no order with that number. */
    @Transactional
    public Optional<Long> request(String orderReference, String reason) {

        return orderRepository.findByReference(orderReference).map(order -> store(order, reason));
    }

    private Long store(CustomerOrder order, String reason) {

        ReturnRequest request = new ReturnRequest();
        request.setOrderId(order.getId());
        request.setReason(reason);
        request.setStatus("REQUESTED");
        request.setRequestedAt(Instant.now());
        Long id = returnRequestRepository.save(request).getId();
        log.info("return requested for order {}", order.getReference());
        events.publishEvent(new ReturnRequested(id, order.getReference()));
        return id;
    }
}
