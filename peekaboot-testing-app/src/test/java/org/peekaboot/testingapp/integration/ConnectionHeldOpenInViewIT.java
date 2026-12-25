package org.peekaboot.testingapp.integration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.fixtures.HeldConnectionFixtureController;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/**
 * Spring Boot's default {@code spring.jpa.open-in-view=true}: the request's EntityManager keeps the connection of
 * a repository read until the request ends, so a call after the read holds it without any transaction around the
 * two. {@link ConnectionHeldIT} runs the same request with open-in-view off.
 */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.jpa.open-in-view=true")
@ActiveProfiles("test")
class ConnectionHeldOpenInViewIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(TestImages.POSTGRES);

    @LocalServerPort
    private int port;

    private TraceApiClient traces;

    @BeforeEach
    void connect() {
        traces = new TraceApiClient(port);
    }

    @Test
    void aReadBeforeACallHoldsTheConnectionThroughTheCall() {
        JsonNode trace = HeldConnectionTraces.warmedTrace(traces, HeldConnectionFixtureController.READ_THEN_CALL_PATH);

        JsonNode connection = HeldConnectionTraces.connection(trace);
        JsonNode call = HeldConnectionTraces.partnerCall(trace);
        HeldConnectionTraces.assertHeldThroughThePartnerCall(HeldConnectionTraces.heldIssueOn(trace, connection), call);
    }
}
