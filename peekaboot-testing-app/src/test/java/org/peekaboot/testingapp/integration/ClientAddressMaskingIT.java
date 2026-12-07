package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/** CF-Connecting-IP and X-Real-IP are the client-address headers that survive the demo's native forwarding. */
class ClientAddressMaskingIT extends TestingAppITBase {

    @Test
    void theTraceApiShowsClientAddressHeadersMaskedAndForwardedHostAsSent() {
        ResponseEntity<Void> response = api.restClient()
                .get()
                .uri("/persons")
                .header("X-Forwarded-For", "203.0.113.7")
                .header("CF-Connecting-IP", "203.0.113.8")
                .header("X-Real-IP", "203.0.113.9")
                .header("X-Forwarded-Host", "demo.example")
                .retrieve()
                .toBodilessEntity();

        JsonNode trace =
                traces.awaitTrace(TraceApiClient.traceIdOf(response.getHeaders()), TraceApiClient.ROOT_SPAN_EXPORTED);

        Map<String, String> headers = new HashMap<>();
        trace.path("data")
                .path("httpExchange")
                .path("request")
                .path("headers")
                .properties()
                .forEach(header -> headers.put(
                        header.getKey().toLowerCase(Locale.ROOT),
                        header.getValue().asString()));
        assertThat(headers)
                .containsEntry("x-forwarded-for", "******")
                .containsEntry("cf-connecting-ip", "******")
                .containsEntry("x-real-ip", "******")
                .containsEntry("x-forwarded-host", "demo.example");
    }
}
