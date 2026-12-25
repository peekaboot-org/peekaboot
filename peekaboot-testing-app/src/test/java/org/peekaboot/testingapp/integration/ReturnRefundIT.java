package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.entity.ReturnRequest;
import org.peekaboot.testingapp.messaging.BrokerSender;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.peekaboot.testingapp.repository.ReturnRequestRepository;
import org.peekaboot.testingapp.returns.ReturnRequested;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;

/** A return's refund, made off a real broker after the customer has the confirmation. */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.messaging.enabled=true")
@ActiveProfiles("test")
class ReturnRefundIT implements MessagingSidecars {

    private static final String DEAD_LETTERS = "returns.requested-dlt";

    private static final String ERROR_HANDLER_LOGGER = "org.peekaboot.testingapp.messaging.MessagingConfiguration";

    @LocalServerPort
    private int port;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ReturnRequestRepository returnRequestRepository;

    @Autowired
    private BrokerSender brokerSender;

    @Autowired
    private JdbcClient orders;

    private TraceApiClient traces;

    @BeforeEach
    void seedOrders() {
        seed("PK-1001", "PAY-1001");
        seed("PK-1003", null);
        traces = new TraceApiClient(port);
    }

    @Test
    void aReturnIsRefunded() {
        ResponseEntity<String> requested = request("PK-1001");

        assertThat(requested.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        await().atMost(PeekabootApi.ASYNC_TIMEOUT)
                .untilAsserted(() -> assertThat(statusOfReturnFor("PK-1001")).isEqualTo("REFUNDED"));
    }

    @Test
    void aReturnWithoutAPaymentReferenceIsConfirmedAndDeadLettered() {
        ResponseEntity<String> requested = request("PK-1003");

        assertThat(requested.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(traces.api().get(requested.getHeaders().getLocation().getPath()))
                .contains("We have received your return", "PK-1003", "id=\"scenario-banner\"");
        JsonNode trace = traces.awaitTrace(
                TraceApiClient.traceIdOf(requested.getHeaders()),
                awaited -> failedConsumers(awaited).size() >= 3
                        && !deadLetters(awaited).isEmpty());

        assertThat(trace.path("summary").path("request").path("path").asString())
                .isEqualTo("/returns");
        assertThat(SpanTree.spansOfKind(trace, "CONSUMER")).hasSize(3);
        assertThat(failedConsumers(trace))
                .hasSize(3)
                .allSatisfy(consumer -> assertThat(
                                consumer.path("exception").path("type").asString(""))
                        .contains("MissingPaymentReferenceException"));
        assertThat(deadLetters(trace)).hasSize(1);
        assertThat(trace.path("summary").path("outcome").asString()).isEqualTo("ERROR");
        assertThat(trace.path("summary").path("buckets").valueStream().map(JsonNode::asString))
                .contains("ERRORS");
        assertThat(logs(trace, "INFO"))
                .extracting(log -> log.path("message").asString())
                .containsSubsequence(
                        "return requested for order PK-1003",
                        "refunding order PK-1003",
                        "refunding order PK-1003",
                        "refunding order PK-1003");
        assertThat(logs(trace, "ERROR")).singleElement().satisfies(log -> {
            assertThat(log.path("message").asString()).isEqualTo("dead-lettering returns.requested message PK-1003");
            assertThat(log.path("stackTrace").asString())
                    .contains("cannot refund order PK-1003: it has no payment reference, so it was never paid");
        });
        assertThat(statusOfReturnFor("PK-1003")).isEqualTo("REQUESTED");
    }

    /** The demo's reset restarts the ids, so a message still on its way can name another order's return. */
    @Test
    void aMessageNamingAnotherOrdersReturnRefundsNothing() {
        seed("PK-1002", "PAY-1002");
        ReturnRequest other = new ReturnRequest();
        other.setOrderId(
                orderRepository.findByReference("PK-1002").orElseThrow().getId());
        other.setReason("");
        other.setStatus("REQUESTED");
        other.setRequestedAt(Instant.parse("2026-08-22T08:05:00Z"));
        long otherReturn = returnRequestRepository.save(other).getId();

        try (LogCapture errors = LogCapture.attach(ERROR_HANDLER_LOGGER, Level.ERROR)) {
            assertThat(brokerSender.send("returns.requested", "PK-1001", new ReturnRequested(otherReturn, "PK-1001")))
                    .isEmpty();

            await().atMost(PeekabootApi.ASYNC_TIMEOUT)
                    .untilAsserted(() -> assertThat(errors.events())
                            .extracting(ILoggingEvent::getFormattedMessage)
                            .containsExactly("dead-lettering returns.requested message PK-1001"));
        }
        assertThat(statusOfReturnFor("PK-1002")).isEqualTo("REQUESTED");
    }

    private void seed(String reference, String paymentReference) {
        if (orderRepository.findByReference(reference).isEmpty()) {
            CustomerOrder order = new CustomerOrder();
            order.setReference(reference);
            order.setCustomerId(1L);
            order.setStatus("PLACED");
            order.setPlacedAt(Instant.parse("2026-08-19T08:05:00Z"));
            order.setPaymentReference(paymentReference);
            orderRepository.save(order);
        }
    }

    private ResponseEntity<String> request(String reference) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("order", reference);
        form.add("reason", "Does not fit");
        return traces.api().postForm("/returns", form);
    }

    private String statusOfReturnFor(String reference) {
        return orders.sql("SELECT r.status FROM return_request r JOIN customer_order o ON o.id = r.order_id"
                        + " WHERE o.reference = ?")
                .param(reference)
                .query(String.class)
                .single();
    }

    private static List<JsonNode> failedConsumers(JsonNode trace) {
        return SpanTree.spansOfKind(trace, "CONSUMER").stream()
                .filter(consumer -> "ERROR".equals(consumer.path("status").asString("")))
                .toList();
    }

    private static List<JsonNode> deadLetters(JsonNode trace) {
        return SpanTree.spansOfKind(trace, "PRODUCER").stream()
                .filter(producer -> DEAD_LETTERS.equals(
                        producer.path("tags").path("messaging.destination.name").asString("")))
                .toList();
    }

    private static List<JsonNode> logs(JsonNode trace, String level) {
        return trace.path("data")
                .path("logs")
                .valueStream()
                .filter(log -> level.equals(log.path("level").asString("")))
                .toList();
    }
}
