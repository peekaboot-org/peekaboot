package org.peekaboot.testingapp.integration;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.mysql.MySQLContainer;

/**
 * A MySQL inventory beside the H2 orders, Redis as the cache, and the payment and shipping services on the
 * profile service's go-httpbin, wired into the context of a {@code @StartsContainers} test class that implements
 * this beside {@link ProfileServiceSidecar}. JUnit, Testcontainers and Spring read the fields and the methods
 * through the interface.
 */
public interface CallTargetSidecars {

    // No @ServiceConnection: that would hand MySQL to the primary DataSource's connection details.
    @Container
    MySQLContainer MYSQL = new MySQLContainer(TestImages.MYSQL);

    @Container
    @ServiceConnection
    GenericContainer<?> REDIS = new GenericContainer<>(TestImages.REDIS).withExposedPorts(6379);

    @DynamicPropertySource
    static void inventoryOnMySql(DynamicPropertyRegistry registry) {
        registry.add("app.datasource.inventory.url", MYSQL::getJdbcUrl);
        registry.add("app.datasource.inventory.username", MYSQL::getUsername);
        registry.add("app.datasource.inventory.password", MYSQL::getPassword);
    }

    /** Beside the profile service's key, so an order's charge and the cart's shipping rate call real keyed services. */
    @DynamicPropertySource
    static void paymentAndShippingOnHttpbin(DynamicPropertyRegistry registry) {
        registry.add("app.payment-service.url", () -> ProfileServiceSidecar.httpbinUrl() + "/delay/0.8");
        registry.add("app.shipping-service.url", () -> ProfileServiceSidecar.httpbinUrl() + "/status/503");
    }
}
