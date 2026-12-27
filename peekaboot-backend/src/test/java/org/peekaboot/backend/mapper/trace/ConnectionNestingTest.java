package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.span;

import io.micrometer.tracing.Span;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.testsupport.Spans;
import org.peekaboot.backend.testsupport.Spans.SpanBuilder;
import org.peekaboot.backend.tracing.event.SpanData;

/** Which parent the served tree gives each span, against the spans' recorded parents. */
class ConnectionNestingTest {

    private static final String POOL = "orders-db";

    private static final SpanData HANDLER = span("handler")
            .named("http get /orders")
            .kind(Span.Kind.SERVER)
            .at(0, 1000)
            .build();

    /** A connection as both JDBC modes record it, beside its statements under the span that opened it. */
    private static SpanBuilder connection(String spanId, String pool, long startMs, long durationMs) {
        return span(spanId)
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(startMs, durationMs)
                .tag("jdbc.datasource.name", "test")
                .tag("jdbc.datasource.pool", pool)
                .tag("jdbc.datasource.driver", "org.postgresql.Driver");
    }

    /** A statement as the default mode records it with Hikari: the pool tagged, no datasource name. */
    private static SpanBuilder defaultModeStatement(String spanId, String pool, long startMs, long durationMs) {
        return span(spanId)
                .named("SELECT customer_order")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(startMs, durationMs)
                .tag("db.system.name", "postgresql")
                .tag("db.query.text", "select * from customer_order")
                .tag("jdbc.datasource.pool", pool);
    }

    /** A statement as the plain mode records it: the pool and the database tagged. */
    private static SpanBuilder plainModeStatement(String spanId, long startMs, long durationMs) {
        return span(spanId)
                .named("query")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(startMs, durationMs)
                .tag("jdbc.query[0]", "insert into customer_order values (?)")
                .tag("jdbc.datasource.name", "test")
                .tag("jdbc.datasource.pool", POOL);
    }

    private static SpanBuilder jdbcSpanNamed(String spanId, String name, long startMs, long durationMs) {
        return span(spanId)
                .named(name)
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(startMs, durationMs)
                .tag("jdbc.datasource.name", "test")
                .tag("jdbc.datasource.pool", POOL);
    }

    /** Each span's parent in the served tree, by span id. */
    private static Map<String, String> treeParents(SpanData... spans) {
        Map<String, String> parents = new LinkedHashMap<>();
        for (SpanData span : ConnectionNesting.regrouped(List.of(spans), HANDLER)) {
            parents.put(span.spanId(), span.parentId());
        }
        return parents;
    }

    @Test
    void statementsResultSetsAndGeneratedKeysBesideTheirConnectionMoveUnderIt() {
        Map<String, String> parents = treeParents(
                HANDLER,
                connection("connection", POOL, 100, 200).build(),
                defaultModeStatement("select", POOL, 110, 10).build(),
                jdbcSpanNamed("result-set", "result-set", 120, 5)
                        .tag("jdbc.row-count", "3")
                        .build(),
                plainModeStatement("insert", 130, 10).build(),
                jdbcSpanNamed("keys", "generated-keys", 140, 1).build());

        assertThat(parents)
                .containsEntry("select", "connection")
                .containsEntry("result-set", "connection")
                .containsEntry("insert", "connection")
                .containsEntry("keys", "connection")
                .containsEntry("connection", "handler");
    }

    /** The default mode without Hikari tags no jdbc.* on a statement, so its db.* tags and text identify it. */
    @Test
    void aStatementWithoutJdbcTagsAndItsResultSetMoveUnderTheirConnectionTogether() {
        SpanData noPoolConnection = span("connection")
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(100, 200)
                .tag("jdbc.datasource.driver", "org.postgresql.Driver")
                .build();
        SpanData statement = span("select")
                .named("SELECT customer_order")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(110, 10)
                .tag("db.system.name", "postgresql")
                .tag("db.query.text", "select * from customer_order")
                .build();
        SpanData resultSet = span("result-set")
                .named("result-set")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(120, 5)
                .tag("jdbc.row-count", "3")
                .build();

        assertThat(treeParents(HANDLER, noPoolConnection, statement, resultSet))
                .containsEntry("select", "connection")
                .containsEntry("result-set", "connection");
    }

    /** Only the served tree moves: the span the bundle stored keeps the parent the instrumentation recorded. */
    @Test
    void theRecordedSpanKeepsItsParent() {
        SpanData statement = defaultModeStatement("select", POOL, 110, 10).build();

        ConnectionNesting.regrouped(
                List.of(HANDLER, connection("connection", POOL, 100, 200).build(), statement), HANDLER);

        assertThat(statement.parentId()).isEqualTo("handler");
    }

    @Test
    void aStatementOutsideEveryConnectionStays() {
        Map<String, String> parents = treeParents(
                HANDLER,
                connection("connection", POOL, 100, 200).build(),
                defaultModeStatement("before", POOL, 50, 10).build(),
                defaultModeStatement("after", POOL, 301, 10).build());

        assertThat(parents).containsEntry("before", "handler").containsEntry("after", "handler");
    }

    @Test
    void aStatementStartingAsItsConnectionStartsMovesUnderIt() {
        assertThat(treeParents(
                        HANDLER,
                        connection("connection", POOL, 100, 200).build(),
                        defaultModeStatement("select", POOL, 100, 10).build()))
                .containsEntry("select", "connection");
    }

    /** A zero-length statement on the exact instant its connection ends still ran on it. */
    @Test
    void aZeroLengthStatementAtTheConnectionsEndMovesUnderIt() {
        assertThat(treeParents(
                        HANDLER,
                        connection("connection", POOL, 100, 200).build(),
                        defaultModeStatement("select", POOL, 300, 0).build()))
                .containsEntry("select", "connection");
    }

    @Test
    void aStatementWhereOneConnectionEndsAndTheNextOfItsPoolStartsStays() {
        assertThat(treeParents(
                        HANDLER,
                        connection("first", POOL, 100, 200).build(),
                        connection("second", POOL, 300, 100).build(),
                        defaultModeStatement("select", POOL, 300, 0).build()))
                .containsEntry("select", "handler");
    }

    @Test
    void aStatementInsideTwoOverlappingConnectionsOfItsPoolStays() {
        Map<String, String> parents = treeParents(
                HANDLER,
                connection("outer", POOL, 100, 400).build(),
                connection("inner", POOL, 200, 100).build(),
                defaultModeStatement("ambiguous", POOL, 250, 10).build(),
                defaultModeStatement("outer-only", POOL, 400, 10).build());

        assertThat(parents).containsEntry("ambiguous", "handler").containsEntry("outer-only", "outer");
    }

    @Test
    void ofTwoOverlappingConnectionsAStatementTakesTheOneOfItsPool() {
        Map<String, String> parents = treeParents(
                HANDLER,
                connection("orders", POOL, 100, 400).build(),
                connection("inventory", "inventory-db", 200, 100).build(),
                defaultModeStatement("stock", "inventory-db", 250, 10).build(),
                defaultModeStatement("order", POOL, 260, 10).build());

        assertThat(parents).containsEntry("stock", "inventory").containsEntry("order", "orders");
    }

    /** A JDBC span that names no pool could belong to any connection, so only one holding it decides. */
    @Test
    void aSpanWithoutAPoolMovesUnderTheOneConnectionHoldingIt() {
        SpanData withoutPool = span("keys")
                .named("generated-keys")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(150, 1)
                .tag("jdbc.row-count", "1")
                .build();

        assertThat(treeParents(HANDLER, connection("connection", POOL, 100, 200).build(), withoutPool))
                .containsEntry("keys", "connection");
    }

    @Test
    void aSpanWithoutAPoolInsideTwoConnectionsOfDifferentPoolsStays() {
        SpanData withoutPool = span("keys")
                .named("generated-keys")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(250, 1)
                .tag("jdbc.row-count", "1")
                .build();

        assertThat(treeParents(
                        HANDLER,
                        connection("orders", POOL, 100, 400).build(),
                        connection("inventory", "inventory-db", 200, 100).build(),
                        withoutPool))
                .containsEntry("keys", "handler");
    }

    /** A connection that names no pool could be any pool's, so a statement's pool cannot rule it out. */
    @Test
    void aStatementMovesUnderAConnectionThatNamesNoPool() {
        SpanData withoutPool = span("connection")
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(100, 200)
                .tag("jdbc.datasource.driver", "org.postgresql.Driver")
                .build();

        assertThat(treeParents(
                        HANDLER,
                        withoutPool,
                        defaultModeStatement("select", POOL, 110, 10).build()))
                .containsEntry("select", "connection");
    }

    /** The fixed datasource-micrometer records statements under their connection, which may hold another connection. */
    @Test
    void aStatementAlreadyUnderAConnectionStays() {
        Map<String, String> parents = treeParents(
                HANDLER,
                connection("outer", POOL, 100, 400).build(),
                connection("inner", POOL, 200, 100).parent("outer").build(),
                defaultModeStatement("outer-statement", POOL, 250, 10)
                        .parent("outer")
                        .build(),
                defaultModeStatement("inner-statement", POOL, 260, 10)
                        .parent("inner")
                        .build());

        assertThat(parents)
                .containsEntry("outer-statement", "outer")
                .containsEntry("inner-statement", "inner")
                .containsEntry("inner", "outer");
    }

    @Test
    void aConnectionNeverMovesUnderAnother() {
        assertThat(treeParents(
                        HANDLER,
                        connection("outer", POOL, 100, 400).build(),
                        connection("inner", POOL, 200, 100).build()))
                .containsEntry("outer", "handler")
                .containsEntry("inner", "handler");
    }

    @Test
    void aStatementWithoutAConnectionAndAConnectionWithoutStatementsStay() {
        SpanData alone = defaultModeStatement("alone", POOL, 110, 10).build();
        SpanData idle = connection("idle", POOL, 100, 200).parent("other").build();

        assertThat(treeParents(HANDLER, alone, idle))
                .containsEntry("alone", "handler")
                .containsEntry("idle", "other");
    }

    @Test
    void aConnectionUnderAnotherParentTakesNothing() {
        assertThat(treeParents(
                        HANDLER,
                        connection("elsewhere", POOL, 100, 200)
                                .parent("repository")
                                .build(),
                        defaultModeStatement("select", POOL, 110, 10).build()))
                .containsEntry("select", "handler");
    }

    @Test
    void aCallThatIsNoJdbcSpanStays() {
        SpanData httpCall = span("http")
                .named("http post")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(150, 50)
                .tag("http.url", "http://partner/orders")
                .build();
        SpanData redis = span("redis")
                .named("get")
                .kind(Span.Kind.CLIENT)
                .parent("handler")
                .at(160, 1)
                .tag("db.system", "redis")
                .build();

        assertThat(treeParents(HANDLER, connection("connection", POOL, 100, 200).build(), httpCall, redis))
                .containsEntry("http", "handler")
                .containsEntry("redis", "handler");
    }

    /** The tree hangs from the root, so even a root that is a statement beside a connection keeps its place. */
    @Test
    void theRootStays() {
        SpanData statementRoot = defaultModeStatement("select", POOL, 110, 10)
                .remoteParent("caller")
                .build();
        SpanData connection =
                connection("connection", POOL, 100, 200).remoteParent("caller").build();

        List<SpanData> regrouped = ConnectionNesting.regrouped(List.of(statementRoot, connection), statementRoot);

        assertThat(regrouped).containsExactly(statementRoot, connection);
    }

    @Test
    void aSpanOrAConnectionWithoutTimesStays() {
        SpanData unstarted = Spans.withoutTimes(
                defaultModeStatement("unstarted", POOL, 110, 10).build());
        SpanData unended =
                Spans.withoutTimes(connection("unended", POOL, 100, 200).build());
        SpanData besideUnended =
                defaultModeStatement("beside-unended", POOL, 150, 10).build();

        assertThat(treeParents(HANDLER, connection("connection", POOL, 100, 200).build(), unstarted))
                .containsEntry("unstarted", "handler");
        assertThat(treeParents(HANDLER, unended, besideUnended)).containsEntry("beside-unended", "handler");
    }

    @Test
    void aTraceWithoutConnectionsIsReturnedAsItCame() {
        List<SpanData> spans =
                List.of(HANDLER, defaultModeStatement("select", POOL, 110, 10).build());

        assertThat(ConnectionNesting.regrouped(spans, HANDLER)).isSameAs(spans);
    }
}
