package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.testingapp.TestingAppTest;
import org.peekaboot.testingapp.repository.CartLineRepository;
import org.peekaboot.testingapp.shipping.ShippingRates;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * The shipping service is a real go-httpbin: what the cart leaves in its trace while it only answers 503, and how a
 * rate it does answer is read.
 */
@StartsContainers
@TestingAppTest
class CartTraceIT implements ProfileServiceSidecar {

    @LocalServerPort
    private int port;

    @Autowired
    private CartLineRepository cartLines;

    @Autowired
    private RestClient.Builder restClientBuilder;

    @DynamicPropertySource
    static void shippingFails(DynamicPropertyRegistry registry) {
        registry.add("app.shipping-service.url", () -> ProfileServiceSidecar.httpbinUrl() + "/status/503");
    }

    @Test
    void theCartAsksADeadServiceFourTimesAndAnswers200() {
        OrderFixtures.fillCart(cartLines);
        TraceApiClient traces = new TraceApiClient(port);

        ResponseEntity<String> page =
                traces.api().restClient().get().uri("/cart").retrieve().toEntity(String.class);

        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody()).contains("<td id=\"shipping\">9.90</td>");
        String traceId = TraceApiClient.traceIdOf(page.getHeaders());
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.COMPLETE);
        List<JsonNode> calls = SpanTree.spansOfKind(trace, "CLIENT").stream()
                .filter(span -> span.path("tags").has("client.name"))
                .toList();
        assertThat(calls).hasSize(4).allSatisfy(call -> {
            assertThat(call.path("status").asString("")).isEqualTo("ERROR");
            assertThat(call.path("tags").path("status").asString("")).isEqualTo("503");
        });
        assertThat(trace.path("summary").path("durationMs").asLong()).isGreaterThanOrEqualTo(900);
        assertThat(trace.path("data").path("logs").valueStream())
                .filteredOn(log -> "WARN".equals(log.path("level").asString("")))
                .singleElement()
                .satisfies(log -> assertThat(log.path("message").asString(""))
                        .isEqualTo("no shipping rate for 3 items, using the flat rate: 9.90"));
        // the page succeeded, yet its failed calls file the trace under Errors
        traces.awaitTraceInBucket("errors", traceId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "text/plain"})
    void anAnsweredRateIsTheShippingCost(String contentType) {
        String twelveFifty = Base64.getEncoder().encodeToString("12.50".getBytes(StandardCharsets.US_ASCII));
        ShippingRates rates = new ShippingRates(
                restClientBuilder,
                ProfileServiceSidecar.httpbinUrl() + "/base64/" + twelveFifty + "?content-type=" + contentType);

        try (LogCapture logs = LogCapture.attach(ShippingRates.class)) {
            assertThat(rates.rateFor(3)).isEqualByComparingTo("12.50");
            assertThat(logs.appender().list).isEmpty();
        }
    }
}
