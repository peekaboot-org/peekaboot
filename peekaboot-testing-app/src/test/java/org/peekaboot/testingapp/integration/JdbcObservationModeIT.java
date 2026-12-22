package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.peekaboot.fixtures.LiteralStatementsFixtureController;
import org.peekaboot.fixtures.PlainStatementFixtureController;
import org.springframework.aop.SpringProxy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.ClassUtils;
import tools.jackson.databind.JsonNode;

/**
 * What the Queries tab and panel show in the JDBC observation mode of this run: OpenTelemetry's,
 * which the starter ships, or datasource-micrometer's plain one, which a build that excludes
 * {@code datasource-micrometer-opentelemetry} gets. The plain-jdbc run sets
 * {@code peekaboot.it.jdbc-mode=plain}.
 */
class JdbcObservationModeIT extends TestingAppITBase {

    private static final String JDBC_MODE = System.getProperty("peekaboot.it.jdbc-mode", "open-telemetry");

    private static final boolean PLAIN = "plain".equals(JDBC_MODE);

    private static final String OPEN_TELEMETRY_CONVENTION =
            "net.ttddyy.observation.tracing.opentelemetry.OpenTelemetryQueryObservationConvention";

    private static final String OPEN_TELEMETRY_STATEMENT_TAG = "db.query.text";

    private static final String PLAIN_STATEMENT_TAG = "jdbc.query[0]";

    private static final String MASKED_STATEMENT_TAG = "peekaboot.db.query.text";

    @Autowired
    private TraceStore traceStore;

    @Autowired
    private DataSource dataSource;

    @Test
    void theQuerySpansFollowTheModeOfThisRun() {
        assertThat(ClassUtils.isPresent(OPEN_TELEMETRY_CONVENTION, null))
                .as("the OpenTelemetry JDBC module on the classpath of a %s run", JDBC_MODE)
                .isEqualTo(!PLAIN);

        String traceId = traces.get("/persons");
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode query = queriesOf(trace).getFirst();
        Map<String, String> tags = storedSpan(traceId, query).tags();
        if (PLAIN) {
            assertThat(tags).containsKey(PLAIN_STATEMENT_TAG).doesNotContainKey(OPEN_TELEMETRY_STATEMENT_TAG);
        } else {
            assertThat(tags).containsKey(OPEN_TELEMETRY_STATEMENT_TAG);
        }
    }

    @Test
    void aConnectionIsAPlainJdkProxy() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            assertThat(Proxy.isProxyClass(connection.getClass())).isTrue();
            assertThat(connection).isNotInstanceOf(SpringProxy.class);
        }
    }

    /** A rate reads above 0 only in the tick after its request, so the stream is watched from before it. */
    @Test
    void theQueriesPanelFills() {
        try (InsightsTicks ticks = InsightsTicks.on(port)) {
            traces.get("/persons");

            JsonNode values = ticks.nextMatching(tick ->
                            tick.path("values").path("jdbc-queries.rate").asDouble(0) > 0)
                    .path("values");

            assertThat(values.path("jdbc-queries.avg").isNumber())
                    .as("jdbc-queries.avg in %s", values)
                    .isTrue();
            assertThat(values.path("jdbc-queries.avg").asDouble()).isFinite();
        }
    }

    /**
     * Peekaboot names the product from the connection's JDBC URL in either mode. Without that,
     * datasource-micrometer's OpenTelemetry module calls H2 {@code other_sql} and plain mode
     * falls back to the pool's name or the connection's catalog.
     */
    @Test
    void aQueryOnH2IsLabelledH2InEitherMode() {
        String traceId = traces.get("/persons");
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(queriesOf(trace))
                .allSatisfy(
                        query -> assertThat(query.path("dbSystem").asString("")).isEqualTo("H2"));
    }

    /**
     * JSqlParser rejects H2's {@code MERGE ... KEY}, so the OpenTelemetry convention records no text; Peekaboot's
     * masked text stands in. The plain convention records the statement itself, as written, so Peekaboot masks that
     * in place.
     */
    @Test
    void aPlainStatementShowsItsLiteralsMaskedInEitherMode() {
        String traceId = traces.get(PlainStatementFixtureController.PATH);
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode merge = queriesOf(trace).stream()
                .filter(query ->
                        query.path("statement").path("text").asString("").startsWith("MERGE"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no MERGE query in " + trace));
        SpanData span = storedSpan(traceId, merge);
        String masked = "MERGE INTO walk_gap_scratch KEY (id) VALUES (?, ?)";
        assertThat(merge.path("statement").path("text").asString()).isEqualTo(masked);
        assertThat(trace.toString()).doesNotContain(PlainStatementFixtureController.SECRET);
        if (PLAIN) {
            assertThat(span.tags()).containsEntry(PLAIN_STATEMENT_TAG, masked).doesNotContainKey(MASKED_STATEMENT_TAG);
        } else {
            assertThat(span.name()).isEqualTo("MERGE");
        }
    }

    /** A call and a batch, whichever way the instrumentation records them, leave no literal in the trace. */
    @Test
    void aCallAndABatchShowNoLiteralsInEitherMode() {
        String traceId = traces.get(LiteralStatementsFixtureController.PATH);
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(trace.toString())
                .doesNotContain(LiteralStatementsFixtureController.SECRET_CALL)
                .doesNotContain(LiteralStatementsFixtureController.SECRET_BATCH);
        if (PLAIN) {
            Map<String, SpanData> spans = new HashMap<>();
            queriesOf(trace).forEach(query -> {
                SpanData span = storedSpan(traceId, query);
                spans.put(span.tags().get(PLAIN_STATEMENT_TAG), span);
            });
            SpanData call = spans.get("{call CONCAT(?, ?)}");
            assertThat(call).as("the call among %s", spans.keySet()).isNotNull();
            assertThat(call.name()).isEqualTo("query");
            SpanData batch = spans.get("INSERT INTO literal_scratch VALUES (?, ?)");
            assertThat(batch).as("the batch among %s", spans.keySet()).isNotNull();
            assertThat(batch.tags()).containsEntry("jdbc.query[1]", "INSERT INTO literal_scratch VALUES (?, ?)");
            assertThat(spans).containsKey("SELECT note FROM literal_scratch WHERE id = ?");
        }
    }

    private static List<JsonNode> queriesOf(JsonNode trace) {
        List<JsonNode> queries =
                trace.path("data").path("queries").valueStream().toList();
        assertThat(queries)
                .as("queries of %s", trace.path("summary").path("traceId"))
                .isNotEmpty();
        return queries;
    }

    /** The trace API serves a query's statement tags as its statement, so the mode is read off the stored span. */
    private SpanData storedSpan(String traceId, JsonNode query) {
        String spanId = query.path("spanId").asString();
        return traceStore.getTrace(traceId).orElseThrow().snapshot().spans().stream()
                .filter(stored -> stored.spanId().equals(spanId))
                .findFirst()
                .orElseThrow();
    }
}
