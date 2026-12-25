package org.peekaboot.testingapp.demo;

import javax.sql.DataSource;
import org.peekaboot.backend.tracing.RecordedTraces;
import org.peekaboot.testingapp.inventory.InventoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.DatabasePopulatorUtils;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Puts the public demo's data back to its seed state, so what visitors add never piles up:
 * the persons, orders and carts by replaying the Flyway seed files, the returns and goods receipts by removing them,
 * the stock by restocking, and the traces, logs and errors Peekaboot recorded by clearing them, since they hold what
 * visitors typed.
 * The insights stay.
 */
@Component
@Profile("demo")
public class DemoDataReset {

    private static final Logger log = LoggerFactory.getLogger(DemoDataReset.class);

    private final DataSource dataSource;
    private final JdbcClient jdbcClient;
    private final TransactionTemplate transaction;
    private final InventoryRepository inventoryRepository;
    private final RecordedTraces recordedTraces;

    public DemoDataReset(
            DataSource dataSource,
            PlatformTransactionManager transactionManager,
            InventoryRepository inventoryRepository,
            RecordedTraces recordedTraces) {

        this.dataSource = dataSource;
        this.jdbcClient = JdbcClient.create(dataSource);
        this.transaction = new TransactionTemplate(transactionManager);
        this.inventoryRepository = inventoryRepository;
        this.recordedTraces = recordedTraces;
    }

    @Scheduled(cron = "0 0 * * * *")
    public void reset() {
        // First, so a reset that fails still forgets what visitors left.
        recordedTraces.clear();
        transaction.executeWithoutResult(status -> {
            // In the order a checkout, an order or a return locks them, so the reset queues behind one instead of
            // deadlocking.
            jdbcClient
                    .sql("TRUNCATE cart_line, customer_order, return_request, person, order_line, goods_receipt"
                            + " RESTART IDENTITY")
                    .update();
            DatabasePopulatorUtils.execute(seedFiles(), dataSource);
        });
        inventoryRepository.restockAll();
        log.info(
                "Reset the demo data: persons, orders and carts to their seed, returns and goods receipts removed, stock to its seeded quantities, traces forgotten");
    }

    private static ResourceDatabasePopulator seedFiles() {

        return new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V2__initial-data.sql"),
                new ClassPathResource("db/migration/V4__order-data.sql"),
                new ClassPathResource("db/migration/V6__cart-and-payment-data.sql"));
    }
}
