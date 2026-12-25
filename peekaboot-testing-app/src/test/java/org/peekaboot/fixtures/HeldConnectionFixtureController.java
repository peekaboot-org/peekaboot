package org.peekaboot.fixtures;

import java.time.Instant;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.order.LocalPortSupplier;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

/**
 * Writes an order on the orders pool and calls a slow partner of this same application over HTTP, once inside the
 * transaction and once before it, and reads orders outside any transaction before the call, the shape open-in-view
 * decides. Every write is rolled back.
 */
@RestController
public class HeldConnectionFixtureController {

    public static final String CALL_IN_TRANSACTION_PATH = "/fixtures/held-connection/call-in-transaction";

    public static final String CALL_BEFORE_TRANSACTION_PATH = "/fixtures/held-connection/call-before-transaction";

    public static final String READ_THEN_CALL_PATH = "/fixtures/held-connection/read-then-call";

    public static final String PARTNER_PATH = "/fixtures/held-connection/partner";

    public static final long PARTNER_DELAY_MS = 300;

    private final OrderRepository orders;

    private final TransactionTemplate transaction;

    private final RestClient partner;

    private final LocalPortSupplier localPort;

    public HeldConnectionFixtureController(
            OrderRepository orders,
            PlatformTransactionManager transactionManager,
            RestClient.Builder restClientBuilder,
            LocalPortSupplier localPort) {
        this.orders = orders;
        this.transaction = new TransactionTemplate(transactionManager);
        this.partner = restClientBuilder.build();
        this.localPort = localPort;
    }

    @GetMapping(value = CALL_IN_TRANSACTION_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String callInTransaction() {
        writeOrderAndRollBack(this::callPartner);
        return "called inside";
    }

    @GetMapping(value = CALL_BEFORE_TRANSACTION_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String callBeforeTransaction() {
        callPartner();
        writeOrderAndRollBack(() -> {});
        return "called before";
    }

    @GetMapping(value = READ_THEN_CALL_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String readThenCall() {
        long count = orders.count();
        callPartner();
        return count + " orders";
    }

    @GetMapping(value = PARTNER_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String partner() throws InterruptedException {
        Thread.sleep(PARTNER_DELAY_MS);
        return "late";
    }

    private void writeOrderAndRollBack(Runnable afterTheWrite) {
        transaction.executeWithoutResult(status -> {
            CustomerOrder order = new CustomerOrder();
            order.setReference("PK-HELD-" + System.nanoTime());
            order.setCustomerId(1L);
            order.setStatus("PLACED");
            order.setPlacedAt(Instant.now());
            orders.save(order);
            afterTheWrite.run();
            // the shared database stays as the test found it
            status.setRollbackOnly();
        });
    }

    private void callPartner() {
        partner.get()
                .uri("http://localhost:{port}" + PARTNER_PATH, localPort.port())
                .retrieve()
                .toBodilessEntity();
    }
}
