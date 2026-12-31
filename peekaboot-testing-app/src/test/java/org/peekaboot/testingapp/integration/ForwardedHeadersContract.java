package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.peekaboot.fixtures.RequestEchoController;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

/**
 * A local run refuses a request that a forwarding proxy relays for another machine, whichever way the
 * host trusts the proxy's headers. A subclass names the strategy; the cases are the same. Only
 * {@code X-Forwarded-For} is sent: on Boot 4.2 the framework filter hides a {@code Forwarded} header
 * without reading it, so that header would behave differently on each line.
 */
@SpringBootTest(
        classes = {TestingApp.class, LocalRunRefusalIT.LocalRun.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
abstract class ForwardedHeadersContract {

    private static final String TRACES = "/peekaboot/api/traces";

    private static final String FORWARDED_FOR = "X-Forwarded-For";

    private static final String ANOTHER_MACHINE = "203.0.113.9";

    private static final String INTRANET_USER = "10.9.9.9";

    private static final String[] LOOPBACK = {"127.0.0.1", "0:0:0:0:0:0:0:1"};

    @LocalServerPort
    private int port;

    /** Boot 4.2 renamed the property; the host sets exactly one of the two names. */
    static String strategyProperty() {
        return BootLine.isAtLeast(4, 2)
                ? "server.request.header.forwarded.strategy"
                : "server.forward-headers-strategy";
    }

    @Test
    void aRequestRelayedForAnotherMachineIsRefused() {
        assertForwardingTakesEffect(ANOTHER_MACHINE);

        assertThat(relayedFor(ANOTHER_MACHINE).statusOf(TRACES)).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void aRelayOfThisMachinesOwnRequestIsAdmitted() {
        assertForwardingTakesEffect(ANOTHER_MACHINE);

        assertThat(relayedFor("127.0.0.1").statusOf(TRACES)).isEqualTo(HttpStatus.OK);
    }

    /** The strategy makes the connection's address the end user's; that public address is never recorded. */
    @Test
    void aClientAddressTheProxyRewroteIsNotRecorded() {
        assertForwardingTakesEffect(ANOTHER_MACHINE);

        assertOnlyTheConnectionIsRecorded(ANOTHER_MACHINE);
    }

    /** X-Forwarded-For is on the masking list, so an intranet user's address stays as hidden as a public one. */
    @Test
    void aPrivateClientAddressTheProxyRewroteIsNotRecorded() {
        assertForwardingTakesEffect(INTRANET_USER);

        assertOnlyTheConnectionIsRecorded(INTRANET_USER);
    }

    /** The strategy trusts a loopback caller as a proxy, yet that caller is still the connection and is recorded. */
    @Test
    void aCallerThatSendsNoForwardingHeaderIsRecordedByItsConnection() {
        JsonNode request = requestOf(traceOf(new PeekabootApi(port)));

        assertThat(request.path("peerAddress").asString()).isIn((Object[]) LOOPBACK);
        assertThat(request.path("forwardedFor")).isEmpty();
    }

    private void assertOnlyTheConnectionIsRecorded(String client) {
        JsonNode trace = traceOf(relayedFor(client));
        JsonNode request = requestOf(trace);

        assertThat(request.path("peerAddress").asString()).isIn((Object[]) LOOPBACK);
        assertThat(request.path("forwardedFor")).isEmpty();
        assertThat(trace.toString()).doesNotContain(client);
    }

    private static JsonNode requestOf(JsonNode trace) {
        return trace.path("data").path("httpExchange").path("request");
    }

    private JsonNode traceOf(PeekabootApi caller) {
        HttpHeaders response = caller.restClient()
                .get()
                .uri(RequestEchoController.REMOTE_ADDRESS_PATH)
                .retrieve()
                .toBodilessEntity()
                .getHeaders();

        return new TraceApiClient(port)
                .awaitTrace(TraceApiClient.traceIdOf(response), TraceApiClient.ROOT_SPAN_EXPORTED);
    }

    private void assertForwardingTakesEffect(String client) {
        assertThat(relayedFor(client).get(RequestEchoController.REMOTE_ADDRESS_PATH))
                .as("the client address the application sees")
                .isEqualTo(client);
    }

    private PeekabootApi relayedFor(String client) {
        return new PeekabootApi(port).withHeader(FORWARDED_FOR, client);
    }
}
