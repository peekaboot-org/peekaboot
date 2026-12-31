package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.peekaboot.backend.tracing.store.RestorableTraceStore;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.repository.PersonRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * {@code GET /peekaboot/api/systems} over real HTTP, against real clients of every kind. The run counters never
 * reset, so the class has a context of its own and checks idleness before it sends any traffic; the ended run comes
 * last, since it ends the run the other tests share.
 */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            CallSpansContract.MESSAGING_ON,
            CallSpansContract.CACHE_ON,
            "peekaboot.it.context=connected-systems"
        })
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ConnectedSystemsIT extends TestingAppITBase
        implements MessagingSidecars, ProfileServiceSidecar, CallTargetSidecars {

    private static final String SYSTEMS = "/peekaboot/api/systems";

    @Autowired
    private PersonRepository personRepository;

    @Autowired
    private RestorableTraceStore traceStore;

    private static JsonNode outgoing(JsonNode systems, String name) {
        return systems.path("outgoing")
                .valueStream()
                .filter(system -> name.equals(system.path("name").asString()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no system " + name + " in " + systems.path("outgoing")));
    }

    private JsonNode systems(String query) {
        return api.getJson(SYSTEMS + query);
    }

    @Test
    @Order(1)
    void shippingServiceIsIdleUntilCalled() {
        assertThat(outgoing(systems(""), "shipping-service").path("idle").asBoolean())
                .isTrue();

        traces.awaitTrace(traces.get("/cart"), TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode shipping = outgoing(systems(""), "shipping-service");
        assertThat(shipping.path("idle").asBoolean()).isFalse();
        assertThat(shipping.at("/traffic/calls").asLong()).isPositive();
    }

    @Test
    @Order(2)
    void theCatalogueListsTheAppsSystems() {
        JsonNode systems = systems("");

        assertThat(systems.path("outgoing")
                        .valueStream()
                        .map(system -> system.path("name").asString()))
                .containsExactly(
                        "inventory-db",
                        "orders-db",
                        "Redis",
                        "Kafka",
                        "payment-service",
                        "profile-service",
                        "shipping-service",
                        "SMTP " + MAILPIT.getHost());
        JsonNode payment = outgoing(systems, "payment-service").path("details");
        assertThat(payment.path("baseUrl").asString()).isEqualTo(ProfileServiceSidecar.httpbinUrl());
        assertThat(payment.path("configKey").asString()).isEqualTo("app.payment-service.url");
        JsonNode mail = outgoing(systems, "SMTP " + MAILPIT.getHost());
        assertThat(mail.path("kind").asString()).isEqualTo("MAIL");
        assertThat(mail.path("callsTraced").asBoolean()).isFalse();
        assertThat(mail.path("idle").asBoolean()).isFalse();
    }

    @Test
    @Order(3)
    void paymentCallsLandOnPaymentService() {
        long profileCalls = outgoing(systems("?window=run"), "profile-service")
                .at("/traffic/calls")
                .asLong();

        ResponseEntity<String> paid = api.postJson("/api/checkout", Map.of());
        traces.awaitTrace(TraceApiClient.traceIdOf(paid.getHeaders()), TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode systems = systems("?window=run");
        assertThat(outgoing(systems, "payment-service").at("/traffic/calls").asLong())
                .isPositive();
        assertThat(outgoing(systems, "profile-service").at("/traffic/calls").asLong())
                .isEqualTo(profileCalls);
    }

    @Test
    @Order(4)
    void numbersMatchTheTracesTheirLinksListInTheRunningApp() {
        sendEveryKindOfTraffic();

        JsonNode systems = systems("?window=run");

        assertThat(systems.path("running").asBoolean()).isTrue();
        assertStoredCountsMatchTheirLinks();
    }

    /** The order's consumer span joins the request's trace, so the broker's consumed row is not consumer-rooted. */
    @Test
    @Order(5)
    void aMessageConsumedInsideARequestsTraceIsCountedAndListed() {
        sendEveryKindOfTraffic();

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            JsonNode kafka = systems("?window=run")
                    .path("incoming")
                    .path("brokers")
                    .valueStream()
                    .filter(broker -> "Kafka".equals(broker.path("system").asString()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no consumed row for Kafka"));
            assertThat(kafka.at("/traffic/calls").asLong()).isPositive();
            assertThat(kafka.at("/traffic/storedTraces").asInt()).isPositive();
            assertThat(listedRows(kafka.path("traffic")))
                    .isEqualTo(kafka.at("/traffic/storedTraces").asInt());
        });
    }

    /** The store ends the run as a restart does before it replays the journal, so the stored traces belong to it. */
    @Test
    @Order(6)
    void numbersMatchTheTracesTheirLinksListInAnEndedRun() {
        sendEveryKindOfTraffic();
        String ended = systems("").path("run").asString();

        traceStore.beginRun(null);
        traceStore.markRunStarted(Instant.now());

        JsonNode systems = systems("?run=" + ended);
        assertThat(systems.path("running").asBoolean()).isFalse();
        assertThat(systems.path("complete").asBoolean()).isFalse();
        assertThat(systems.path("outgoing")
                        .valueStream()
                        .map(system -> system.path("name").asString()))
                .as("no configuration is left to name the services, and they share one httpbin")
                .containsExactly(
                        "inventory-db",
                        "orders-db",
                        "Redis",
                        "Kafka",
                        HTTPBIN.getHost() + ":" + HTTPBIN.getMappedPort(8080));
        assertStoredCountsMatchTheirLinks("&run=" + ended);
    }

    private void sendEveryKindOfTraffic() {
        ResponseEntity<String> placed = OrderFixtures.placeOrder(api, "GADGET-2", 1);
        traces.awaitTrace(
                TraceApiClient.traceIdOf(placed.getHeaders()),
                trace -> !SpanTree.spansOfKind(trace, "CONSUMER").isEmpty());
        traces.awaitTrace(traces.get("/cart"), TraceApiClient.ROOT_SPAN_EXPORTED);
        // a person's page looks up their profile
        ResponseEntity<String> page = api.restClient()
                .get()
                .uri("/persons/"
                        + PersonFixtures.saveGrace(personRepository, "grace@example.com")
                                .getId())
                .accept(MediaType.TEXT_HTML)
                .retrieve()
                .toEntity(String.class);
        traces.awaitTrace(TraceApiClient.traceIdOf(page.getHeaders()), TraceApiClient.ROOT_SPAN_EXPORTED);
    }

    private void assertStoredCountsMatchTheirLinks() {
        assertStoredCountsMatchTheirLinks("");
    }

    /** Traffic may still be arriving, so the two reads are repeated until they are of the same moment. */
    private void assertStoredCountsMatchTheirLinks(String runQuery) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            List<JsonNode> rows = rowsOf(systems("?window=run" + runQuery));
            assertThat(rows).isNotEmpty();
            assertThat(rows)
                    .allSatisfy(row -> assertThat(listedRows(row.path("traffic")))
                            .as("rows the link of %s lists", row.path("label").asString())
                            .isEqualTo(row.at("/traffic/storedTraces").asInt()));
        });
    }

    /** Every row, those that count nothing included, each as {@code label} and {@code traffic}. */
    private static List<JsonNode> rowsOf(JsonNode systems) {
        List<JsonNode> rows = new ArrayList<>();
        JsonNode incoming = systems.path("incoming");
        addRow(rows, "HTTP API", incoming.path("http"));
        incoming.path("http")
                .path("topRoutes")
                .forEach(route -> addRow(
                        rows,
                        route.path("method").asString() + " "
                                + route.path("route").asString(),
                        route));
        incoming.path("brokers")
                .forEach(broker ->
                        addRow(rows, "consumed from " + broker.path("system").asString(), broker));
        addRow(rows, "scheduled", incoming.path("scheduled"));
        systems.path("outgoing")
                .forEach(system -> addRow(rows, system.path("name").asString(), system));
        return rows;
    }

    private static void addRow(List<JsonNode> rows, String label, JsonNode entry) {
        if (entry.isObject()) {
            rows.add(JsonNodeFactory.instance.objectNode().put("label", label).set("traffic", entry.path("traffic")));
        }
    }

    /** The link as served, with a page large enough to hold every row it lists. */
    private int listedRows(JsonNode traffic) {
        StringBuilder template = new StringBuilder("/peekaboot/api/traces?limit=10000");
        List<Object> values = new ArrayList<>();
        traffic.path("traces").propertyStream().forEach(parameter -> {
            template.append('&')
                    .append(parameter.getKey())
                    .append("={v")
                    .append(values.size())
                    .append('}');
            values.add(parameter.getValue().asString());
        });
        return api.getJson(template.toString(), values.toArray()).path("traces").size();
    }
}
