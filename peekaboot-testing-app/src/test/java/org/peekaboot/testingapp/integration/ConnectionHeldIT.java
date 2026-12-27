package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.testingapp.integration.HeldConnectionTraces.ORDERS_POOL;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.peekaboot.fixtures.HeldConnectionFixtureController;
import org.peekaboot.testingapp.TestingAppTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/**
 * A call to another service inside a transaction holds the transaction's connection for the whole call, and
 * Peekaboot raises CONNECTION_HELD on it. The orders run on a real PostgreSQL and the call is real HTTP, in both
 * JDBC modes, with the testing app's {@code spring.jpa.open-in-view=false}.
 */
@StartsContainers
@TestingAppTest
class ConnectionHeldIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(TestImages.POSTGRES);

    @LocalServerPort
    private int port;

    @Autowired
    private TraceStore traceStore;

    private TraceApiClient traces;

    @BeforeEach
    void connect() {
        traces = new TraceApiClient(port);
    }

    @Test
    void aCallInsideTheTransactionRaisesConnectionHeld() {
        JsonNode trace =
                HeldConnectionTraces.warmedTrace(traces, HeldConnectionFixtureController.CALL_IN_TRANSACTION_PATH);

        JsonNode connection = HeldConnectionTraces.connection(trace);
        JsonNode issue = HeldConnectionTraces.heldIssueOn(trace, connection);
        HeldConnectionTraces.assertHeldThroughThePartnerCall(issue, HeldConnectionTraces.partnerCall(trace));
        JsonNode routes = traces.api().getJson("/peekaboot/api/routes");
        assertThat(TraceApiClient.routeRowOf(routes, "GET", HeldConnectionFixtureController.CALL_IN_TRANSACTION_PATH)
                        .path("issueCounts")
                        .path("CONNECTION_HELD")
                        .asInt())
                .as("the warm-up request and the measured one")
                .isEqualTo(2);
        ApiContract contract = ApiContract.servedBy(traces.api());
        contract.assertMatches(
                "/peekaboot/api/traces/{traceId}",
                contract.fetch("/peekaboot/api/traces/" + TraceApiClient.traceId(trace)));
        contract.assertMatches("/peekaboot/api/routes", contract.fetch("/peekaboot/api/routes"));
    }

    @Test
    void aCallBeforeTheTransactionRaisesNothing() {
        JsonNode trace =
                HeldConnectionTraces.warmedTrace(traces, HeldConnectionFixtureController.CALL_BEFORE_TRANSACTION_PATH);

        HeldConnectionTraces.partnerCall(trace);
        HeldConnectionTraces.connection(trace);
        assertThat(SpanTree.issuesOfType(trace, "CONNECTION_HELD")).isEmpty();
    }

    /** Without open-in-view the repository's own transaction returns the connection before the call. */
    @Test
    void aReadOutsideATransactionHoldsNothingThroughTheCall() {
        JsonNode trace = HeldConnectionTraces.warmedTrace(traces, HeldConnectionFixtureController.READ_THEN_CALL_PATH);

        JsonNode connection = HeldConnectionTraces.connection(trace);
        JsonNode call = HeldConnectionTraces.partnerCall(trace);
        assertThat(HeldConnectionTraces.endOf(connection)).isLessThanOrEqualTo(HeldConnectionTraces.startOf(call));
        assertThat(SpanTree.issuesOfType(trace, "CONNECTION_HELD")).isEmpty();
    }

    /**
     * Both JDBC modes record a statement, a result set and generated keys beside their connection, not under it,
     * tagged with its pool. The trace serves them under the connection.
     */
    @Test
    void jdbcSpansRecordedBesideTheirConnectionAreServedUnderIt() {
        JsonNode trace =
                HeldConnectionTraces.warmedTrace(traces, HeldConnectionFixtureController.CALL_BEFORE_TRANSACTION_PATH);

        JsonNode connection = HeldConnectionTraces.connection(trace);
        JsonNode insert = SpanTree.spanWithStatementContaining(trace, "insert into customer_order");
        assertThat(connection.path("tags").path("jdbc.datasource.pool").asString())
                .isEqualTo(ORDERS_POOL);
        assertThat(insert.path("tags").path("jdbc.datasource.pool").asString()).isEqualTo(ORDERS_POOL);
        List<SpanData> stored = traceStore
                .getTrace(TraceApiClient.traceId(trace))
                .orElseThrow()
                .snapshot()
                .spans();
        String handlerId = recordedParentOf(stored, SpanTree.spanId(connection));
        List<String> besideTheConnection = stored.stream()
                .filter(span ->
                        handlerId.equals(span.parentId()) && DbSpans.isJdbcSpan(span) && !DbSpans.isConnection(span))
                .map(SpanData::spanId)
                .toList();
        // Breaks on datasource-micrometer 1.5.2/2.3.2, which records the connection as the parent.
        // https://github.com/jdbc-observations/datasource-micrometer/pull/134
        assertThat(besideTheConnection).as("recorded beside the connection").contains(SpanTree.spanId(insert));
        assertThat(besideTheConnection)
                .as("served under the connection")
                .allSatisfy(spanId -> assertThat(SpanTree.spanId(SpanTree.parentOfSpan(trace, spanId)))
                        .isEqualTo(SpanTree.spanId(connection)));
        assertThat(SpanTree.spanId(SpanTree.parentOfSpan(trace, SpanTree.spanId(connection))))
                .isEqualTo(handlerId);
    }

    private static String recordedParentOf(List<SpanData> stored, String spanId) {
        return stored.stream()
                .filter(span -> span.spanId().equals(spanId))
                .map(SpanData::parentId)
                .findFirst()
                .orElseThrow();
    }
}
