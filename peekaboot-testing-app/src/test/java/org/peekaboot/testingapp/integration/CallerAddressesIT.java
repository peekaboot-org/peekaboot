package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/** What a trace records of who called: the peer only where it is loopback or private, the chain only where unmasked. */
class CallerAddressesIT extends TestingAppITBase {

    /** A client on this machine arrives as either loopback literal, whichever way {@code localhost} resolves. */
    private static final String[] LOOPBACK = {"127.0.0.1", "0:0:0:0:0:0:0:1"};

    private static final String CLIENT = "198.51.100.4";

    private JsonNode requestOfACallWithForwardedFor(TestingAppITBase caller) {
        ResponseEntity<Void> response = caller.api
                .restClient()
                .get()
                .uri("/persons")
                .header("X-Forwarded-For", CLIENT)
                .retrieve()
                .toBodilessEntity();

        return caller.traces
                .awaitTrace(TraceApiClient.traceIdOf(response.getHeaders()), TraceApiClient.ROOT_SPAN_EXPORTED)
                .path("data")
                .path("httpExchange")
                .path("request");
    }

    private static JsonNode callersOfTheSystemsView(TestingAppITBase caller) {
        return caller.api
                .getJson("/peekaboot/api/systems")
                .path("incoming")
                .path("http")
                .path("callers")
                .path("listed");
    }

    @Test
    void withTheDefaultMaskingNoForwardedAddressIsRecorded() {
        JsonNode request = requestOfACallWithForwardedFor(this);

        assertThat(request.path("forwardedFor")).isEmpty();
        assertThat(request.path("peerAddress").asString()).isIn((Object[]) LOOPBACK);
        assertThat(callersOfTheSystemsView(this))
                .anySatisfy(row -> assertThat(row.path("address").asString()).isIn((Object[]) LOOPBACK))
                .noneSatisfy(row -> assertThat(row.path("address").asString()).isEqualTo(CLIENT));
    }

    @Nested
    @SpringBootTest(
            classes = TestingApp.class,
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = "peekaboot.masking.request-headers=X-Real-IP")
    class WithForwardedForUnmasked extends TestingAppITBase {

        @Test
        void withForwardedForUnmaskedTheChainIsRecorded() {
            JsonNode request = requestOfACallWithForwardedFor(this);

            assertThat(request.path("forwardedFor"))
                    .singleElement()
                    .satisfies(entry -> assertThat(entry.asString()).isEqualTo(CLIENT));
            assertThat(request.path("peerAddress").asString()).isIn((Object[]) LOOPBACK);
        }

        /** The first answer already lists the client: its names are looked up in the background, never waited for. */
        @Test
        void theSystemsViewListsTheForwardedClientViaItsPeer() {
            requestOfACallWithForwardedFor(this);

            assertThat(callersOfTheSystemsView(this)).anySatisfy(row -> {
                assertThat(row.path("address").asString()).isEqualTo(CLIENT);
                assertThat(row.path("via").asString()).isIn((Object[]) LOOPBACK);
                assertThat(row.path("names")).isEmpty();
            });
        }
    }
}
