package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.messaging.MessagingProperties;
import org.peekaboot.testingapp.messaging.PartnerIntake;
import org.peekaboot.testingapp.messaging.PartnerSystem;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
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

    private static final String PARTNER_MESSAGE = "/api/messages/partner";

    private static final String TURNED_AWAY = "turned away a partner order without a well-formed run key and SKU";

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

    @Autowired
    private KafkaListenerEndpointRegistry listeners;

    @Autowired
    private MessagingProperties messaging;

    @Autowired
    private PartnerSystem partnerSystem;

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

    @Test
    void aPartnerMessageStartsATraceOfItsOwnThatTheAnswerNames() {
        ResponseEntity<String> answer = traces.api().postJson(PARTNER_MESSAGE, Map.of());

        assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.OK);
        String consumerTraceId =
                PeekabootApi.readJson(answer.getBody()).path("traceId").asString("");
        assertThat(consumerTraceId)
                .matches("^[0-9a-f]{32}$")
                .isNotEqualTo(TraceApiClient.traceIdOf(answer.getHeaders()));
        JsonNode trace = traces.awaitTrace(consumerTraceId, TraceApiClient.COMPLETE);
        assertThat(trace.path("summary").path("rootActionType").asString(""))
                .isEqualTo(RootActionType.MESSAGE_CONSUMER.name());
        JsonNode root = trace.path("data").path("rootSpan");
        assertThat(root.path("kind").asString("")).isEqualTo("CONSUMER");
        assertThat(SpanTree.statementsUnder(root))
                .as("the consumer reads the stock of the partner's SKU")
                .anySatisfy(sql -> assertThat(sql.toLowerCase(Locale.ROOT)).startsWith("select quantity from stock"));
        assertThat(traces.listedTraceIds("rootActionType=" + RootActionType.MESSAGE_CONSUMER.name()))
                .contains(consumerTraceId);
    }

    @Test
    void aPartnerMessageNobodyConsumesAnswersGatewayTimeout() {
        MessageListenerContainer partnerIntake =
                Objects.requireNonNull(listeners.getListenerContainer("partner-intake"), "no partner-intake listener");
        Duration replyTimeout = messaging.partnerReplyTimeout();
        partnerIntake.stop();
        try {
            long started = System.nanoTime();
            ResponseEntity<String> answer = traces.api().postJson(PARTNER_MESSAGE, Map.of());
            Duration waited = Duration.ofNanos(System.nanoTime() - started);

            assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
            assertThat(waited).isGreaterThanOrEqualTo(replyTimeout).isLessThan(replyTimeout.multipliedBy(2));
        } finally {
            partnerIntake.start();
            // later tests need the partition back, or their partner message waits out a rebalance
            await().atMost(PeekabootApi.ASYNC_TIMEOUT)
                    .until(() -> !Objects.requireNonNullElse(partnerIntake.getAssignedPartitions(), List.of())
                            .isEmpty());
        }
    }

    /** The run key and the SKU come off the broker and become lookup keys, so a record must name both the app's way. */
    @Test
    void aPartnerOrderWithoutAWellFormedRunKeyAndSkuIsTurnedAway() {
        try (LogCapture intakeLog = LogCapture.attach(PartnerIntake.class)) {
            partnerSystem.send("not-a-run-key", "{\"sku\":\"WIDGET-3\",\"quantity\":2}");
            partnerSystem.send(UUID.randomUUID().toString(), "{\"sku\":\"<b>WIDGET-3</b>\",\"quantity\":2}");

            await().atMost(PeekabootApi.ASYNC_TIMEOUT)
                    .untilAsserted(() -> assertThat(intakeLog.events())
                            .filteredOn(event -> event.getLevel() == Level.WARN)
                            .extracting(ILoggingEvent::getFormattedMessage)
                            .containsExactly(TURNED_AWAY, TURNED_AWAY));
        }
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
