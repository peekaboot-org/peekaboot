package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;

/** The order pipeline past the request: a real broker carries the placed order, a real SMTP sink takes its mail. */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.messaging.enabled=true")
@ActiveProfiles("test")
class MessagingIT {

    private static final String CONFIRMATION_MAIL = "order.confirmation.mail";

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA = MessagingContainers.kafka();

    @Container
    static final GenericContainer<?> MAILPIT = MessagingContainers.mailpit();

    @DynamicPropertySource
    static void mailOnMailpit(DynamicPropertyRegistry registry) {
        registry.add("app.messaging.mail-url", () -> MessagingContainers.mailUrl(MAILPIT));
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JavaMailSender mailSender;

    private TraceApiClient traces;

    @BeforeEach
    void connect() {
        traces = new TraceApiClient(port);
    }

    @Test
    void aPlacedOrderIsPublishedConsumedAndMailedInItsOwnTrace() {
        ResponseEntity<String> placed = OrderFixtures.placeOrder(traces.api(), "WIDGET-2", 1);
        String reference =
                PeekabootApi.readJson(placed.getBody()).path("reference").asString();

        JsonNode trace = traces.awaitTrace(
                TraceApiClient.traceIdOf(placed.getHeaders()),
                awaited -> !SpanTree.spansNamed(awaited, CONFIRMATION_MAIL).isEmpty());

        assertThat(SpanTree.spansOfKind(trace, "PRODUCER"))
                .singleElement()
                .satisfies(producer -> assertThat(producer.path("tags")
                                .path("messaging.destination.name")
                                .asString(""))
                        .isEqualTo("orders.placed"));
        List<JsonNode> consumers = SpanTree.spansOfKind(trace, "CONSUMER");
        assertThat(consumers).hasSize(1);
        JsonNode consumer = consumers.getFirst();
        assertThat(consumer.path("tags").path("messaging.source.name").asString(""))
                .isEqualTo("orders.placed");
        assertThat(SpanTree.pathTo(trace, CONFIRMATION_MAIL))
                .as("the mail is sent from the consumer")
                .contains(consumer.path("name").asString());
        assertThat(SpanTree.statementsUnder(consumer))
                .as("the consumer reads the order back")
                .anyMatch(sql -> sql.toLowerCase(Locale.ROOT).startsWith("select")
                        && sql.toLowerCase(Locale.ROOT).contains("from customer_order"));
        String subject = "Order " + reference + " confirmed";
        assertThat(Mailpit.messagesTo(MAILPIT, "customer-1@example.com", subject))
                .contains(subject);
    }

    /** Mail to one address can come from more than one test, so a check waits for its own subject. */
    @Test
    void aMailCheckWaitsPastAnEarlierMailToTheSameAddress() {
        String address = "mail-check-" + UUID.randomUUID() + "@example.com";
        send(address, "an earlier mail");
        CompletableFuture<Void> later = CompletableFuture.runAsync(
                () -> send(address, "the awaited mail"), CompletableFuture.delayedExecutor(500, TimeUnit.MILLISECONDS));

        assertThat(Mailpit.messagesTo(MAILPIT, address, "the awaited mail")).contains("the awaited mail");
        later.join();
    }

    @Test
    void theMailServerIsInTheHealthWalk() {
        JsonNode health = traces.api().getJson("/peekaboot/api/health");

        assertThat(health.at("/components/mail/status").asString("")).isEqualTo("UP");
        assertThat(health.at("/components/mail/connection").toString())
                .isEqualTo("{\"host\":\"" + MAILPIT.getHost() + "\",\"port\":" + MessagingContainers.smtpPort(MAILPIT)
                        + "}");
    }

    private void send(String address, String subject) {
        SimpleMailMessage mail = new SimpleMailMessage();
        mail.setFrom("tests@example.com");
        mail.setTo(address);
        mail.setSubject(subject);
        mail.setText(subject);
        mailSender.send(mail);
    }
}
