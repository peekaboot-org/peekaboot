package org.peekaboot.testingapp.integration;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Kafka and Mailpit, wired into the context of a {@code @StartsContainers} test class that implements this.
 * JUnit, Testcontainers and Spring read the fields and the method through the interface, so every class gets
 * the same containers, started and stopped around it.
 */
public interface MessagingSidecars {

    @Container
    @ServiceConnection
    KafkaContainer KAFKA = MessagingContainers.kafka();

    @Container
    GenericContainer<?> MAILPIT = MessagingContainers.mailpit();

    @DynamicPropertySource
    static void mailOnMailpit(DynamicPropertyRegistry registry) {
        registry.add("app.messaging.mail-url", () -> MessagingContainers.mailUrl(MAILPIT));
    }
}
