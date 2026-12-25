package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.peekaboot.fixtures.HeldConnectionFixtureController;
import tools.jackson.databind.JsonNode;

/** Reads what {@link HeldConnectionFixtureController}'s requests left in their traces. */
final class HeldConnectionTraces {

    static final String ORDERS_POOL = "orders-db";

    private HeldConnectionTraces() {}

    /**
     * The trace of the second request to {@code path}. The first JPA use after a start holds its connection while
     * Hibernate prepares the statement, long enough to raise CONNECTION_HELD without any call.
     */
    static JsonNode warmedTrace(TraceApiClient traces, String path) {
        traces.getAndAwaitComplete(path);
        return traces.awaitTrace(traces.get(path), TraceApiClient.COMPLETE);
    }

    /** The CLIENT span of the request to the slow partner. */
    static JsonNode partnerCall(JsonNode trace) {
        List<JsonNode> calls = SpanTree.spansOfKind(trace, "CLIENT").stream()
                .filter(span -> HeldConnectionFixtureController.PARTNER_PATH.equals(
                        span.path("tags").path("uri").asString("")))
                .toList();
        assertThat(calls)
                .as("the partner calls among %s", SpanTree.names(trace))
                .hasSize(1);
        assertThat(calls.getFirst().path("durationMs").asLong())
                .isGreaterThanOrEqualTo(HeldConnectionFixtureController.PARTNER_DELAY_MS);
        return calls.getFirst();
    }

    /** The trace's one connection span; each fixture path opens exactly one. */
    static JsonNode connection(JsonNode trace) {
        List<JsonNode> connections = SpanTree.spansNamed(trace, "connection");
        assertThat(connections)
                .as("the connections among %s", SpanTree.names(trace))
                .hasSize(1);
        JsonNode connection = connections.getFirst();
        assertThat(connection.path("dataSource").asString()).isEqualTo(ORDERS_POOL);
        return connection;
    }

    /** The trace's one CONNECTION_HELD issue, after checking it sits on {@code connection}. */
    static JsonNode heldIssueOn(JsonNode trace, JsonNode connection) {
        List<JsonNode> held = SpanTree.issuesOfType(trace, "CONNECTION_HELD");
        assertThat(held).as("CONNECTION_HELD in %s", trace).hasSize(1);
        JsonNode issue = held.getFirst();
        assertThat(issue.path("spanId").asString()).isEqualTo(SpanTree.spanId(connection));
        return issue;
    }

    /** The values every CONNECTION_HELD raised by a call to the partner carries. */
    static void assertHeldThroughThePartnerCall(JsonNode issue, JsonNode call) {
        assertThat(issue.path("severity").asString()).isEqualTo("warning");
        assertThat(issue.path("unit").asString()).isEqualTo("ms");
        assertThat(issue.path("threshold").asLong()).isEqualTo(100);
        assertThat(issue.path("dataSource").asString()).isEqualTo(ORDERS_POOL);
        long unusedMs = issue.path("unusedMs").asLong();
        assertThat(unusedMs).isGreaterThanOrEqualTo(HeldConnectionFixtureController.PARTNER_DELAY_MS);
        assertThat(issue.path("value").asLong()).isEqualTo(unusedMs);
        assertThat(issue.path("heldMs").asLong()).isGreaterThanOrEqualTo(unusedMs);
        assertThat(issue.path("callSpanIds").valueStream().map(JsonNode::asString))
                .containsExactly(SpanTree.spanId(call));
        assertThat(issue.path("message").asString())
                .startsWith("This connection of " + ORDERS_POOL + " was held for ")
                .endsWith(", during http get. No other request could use it.");
    }

    static long startOf(JsonNode span) {
        return Instant.parse(span.path("startTime").asString()).toEpochMilli();
    }

    static long endOf(JsonNode span) {
        return startOf(span) + span.path("durationMs").asLong();
    }
}
