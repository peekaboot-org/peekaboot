package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.repository.CartLineRepository;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** What a checkout leaves in its trace and its mail, with a real payment service, broker and mail sink. */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.messaging.enabled=true")
@ActiveProfiles("test")
class CheckoutTraceIT implements MessagingSidecars, ProfileServiceSidecar {

    private static final String CONFIRMATION_MAIL = "order.confirmation.mail";

    @LocalServerPort
    private int port;

    @Autowired
    private CartLineRepository cartLines;

    private TraceApiClient traces;

    @DynamicPropertySource
    static void paymentOnHttpbin(DynamicPropertyRegistry registry) {
        registry.add("app.payment-service.url", () -> httpbinUrl() + "/delay/0.8");
    }

    @BeforeEach
    void fillTheCart() {
        OrderFixtures.fillCart(cartLines);
        traces = new TraceApiClient(port);
    }

    @Test
    void theCheckoutHoldsBothConnectionsWhileItPays() {
        ResponseEntity<String> paid = traces.api().postJson("/api/checkout", Map.of());

        assertThat(paid.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode trace = traces.awaitTrace(TraceApiClient.traceIdOf(paid.getHeaders()), TraceApiClient.COMPLETE);
        JsonNode payment = paymentSpan(trace);
        assertThat(payment.path("durationMs").asLong()).isGreaterThanOrEqualTo(800);
        for (String pool : List.of("orders-db", "inventory-db")) {
            assertThat(connectionsOf(trace, pool))
                    .as("a %s connection is held while the payment answers", pool)
                    .anySatisfy(connection -> {
                        assertThat(start(connection)).isBeforeOrEqualTo(start(payment));
                        // durations are whole milliseconds, so each end may read one short
                        assertThat(end(connection).plusMillis(1)).isAfterOrEqualTo(end(payment));
                    });
        }
    }

    @Test
    void oneOrderHasOneMailWhateverItsLines() {
        ResponseEntity<String> paid = traces.api().postJson("/api/checkout", Map.of());

        JsonNode trace = traces.awaitTrace(
                TraceApiClient.traceIdOf(paid.getHeaders()),
                TraceApiClient.COMPLETE.and(awaited ->
                        !SpanTree.spansNamed(awaited, CONFIRMATION_MAIL).isEmpty()));

        assertThat(SpanTree.spansOfKind(trace, "PRODUCER")).hasSize(1);
        assertThat(SpanTree.spansNamed(trace, CONFIRMATION_MAIL)).hasSize(1);
        String reference =
                PeekabootApi.readJson(paid.getBody()).path("reference").asString();
        assertThat(trace.path("data")
                        .path("logs")
                        .valueStream()
                        .map(log -> log.path("message").asString())
                        .filter(message -> message.startsWith("fulfilling order")))
                .as("what the one message's consumer got")
                .containsExactly("fulfilling order " + reference + ": 2 x WIDGET-1, 1 x WIDGET-2");
        String subject = "Order " + reference + " confirmed";
        assertThat(Mailpit.messagesTo(MAILPIT, "customer-1@example.com", subject))
                .containsOnlyOnce(subject);
        assertThat(Mailpit.snippetOf(MAILPIT, subject)).isEqualTo("We are packing 2 x WIDGET-1, 1 x WIDGET-2 for you.");
    }

    @Nested
    @TestPropertySource(properties = "app.messaging.enabled=false")
    class WithAFailingPaymentService {

        @LocalServerPort
        private int failingPort;

        @Autowired
        private OrderRepository orderRepository;

        @Autowired
        private OrderLineRepository orderLineRepository;

        @Autowired
        private CartLineRepository cart;

        @DynamicPropertySource
        static void paymentFails(DynamicPropertyRegistry registry) {
            registry.add("app.payment-service.url", () -> httpbinUrl() + "/status/503");
        }

        @Test
        void aFailedPaymentLeavesNoOrder() {
            OrderFixtures.fillCart(cart);
            PeekabootApi api = new PeekabootApi(failingPort);

            ResponseEntity<String> failed = api.postJson("/api/checkout", Map.of());

            assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            JsonNode trace = new TraceApiClient(failingPort)
                    .awaitTrace(TraceApiClient.traceIdOf(failed.getHeaders()), TraceApiClient.COMPLETE);
            JsonNode payment = paymentSpan(trace);
            assertThat(payment.path("tags").path("status").asString()).isEqualTo("503");
            assertThat(start(SpanTree.spanWithStatementContaining(trace, "insert into customer_order")))
                    .as("the order was written before the payment was refused")
                    .isBeforeOrEqualTo(start(payment));
            assertThat(orderRepository.count()).isZero();
            assertThat(orderLineRepository.count()).isZero();
        }
    }

    private static String httpbinUrl() {
        return "http://" + HTTPBIN.getHost() + ":" + HTTPBIN.getMappedPort(8080);
    }

    /** The one HTTP call the application makes; database spans are CLIENT spans too, without a client.name. */
    private static JsonNode paymentSpan(JsonNode trace) {
        List<JsonNode> calls = SpanTree.spansOfKind(trace, "CLIENT").stream()
                .filter(span -> span.path("tags").has("client.name"))
                .toList();
        assertThat(calls).hasSize(1);
        return calls.getFirst();
    }

    private static List<JsonNode> connectionsOf(JsonNode trace, String pool) {
        return SpanTree.spansNamed(trace, "connection").stream()
                .filter(span -> span.path("tags").valueStream().anyMatch(tag -> pool.equals(tag.asString(""))))
                .toList();
    }

    private static Instant start(JsonNode span) {
        return Instant.parse(span.path("startTime").asString());
    }

    private static Instant end(JsonNode span) {
        return start(span).plusMillis(span.path("durationMs").asLong());
    }
}
