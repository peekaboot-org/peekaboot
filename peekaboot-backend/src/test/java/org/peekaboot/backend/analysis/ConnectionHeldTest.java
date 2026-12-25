package org.peekaboot.backend.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.peekaboot.backend.testsupport.SpanNodes.node;
import static org.peekaboot.backend.testsupport.TraceTrees.tree;

import io.micrometer.tracing.Span;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.api.IssueSeverity;
import org.peekaboot.backend.domain.trace.ConnectionHeldIssue;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.IssueUnit;
import org.peekaboot.backend.domain.trace.SpanEvent;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.SqlStatement;
import org.peekaboot.backend.domain.trace.TraceTree;

class ConnectionHeldTest {

    private static final Instant T0 = Instant.parse("2026-12-25T10:00:00Z");
    private static final Duration THRESHOLD = Duration.ofMillis(100);

    private static Instant at(long ms) {
        return T0.plusMillis(ms);
    }

    private static SpanNode handler(long endMs, SpanNode... children) {
        return node("handler")
                .named("http get /orders")
                .startTime(at(0))
                .durationMs(endMs)
                .children(List.of(children))
                .build();
    }

    /** datasource-micrometer names the database in jdbc.datasource.name, so pools on one database share it. */
    private static final String DATABASE = "test";

    /** A connection as both JDBC modes record it: the pool and the database tagged, its statements beside it. */
    private static SpanNode connection(
            String spanId, String pool, long startMs, long endMs, long acquiredMs, SpanNode... children) {
        return connectionOn(spanId, pool, DATABASE, startMs, endMs, acquiredMs, children);
    }

    private static SpanNode connectionOn(
            String spanId,
            String pool,
            String database,
            long startMs,
            long endMs,
            long acquiredMs,
            SpanNode... children) {
        return node(spanId)
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .startTime(at(startMs))
                .durationMs(endMs - startMs)
                .tags(Map.of(
                        "jdbc.datasource.name",
                        database,
                        "jdbc.datasource.pool",
                        pool,
                        "jdbc.datasource.driver",
                        "org.postgresql.Driver"))
                .events(List.of(new SpanEvent("acquired", at(acquiredMs))))
                .children(List.of(children))
                .build();
    }

    /** A statement as the plain mode records it: the pool and the database tagged. */
    private static SpanNode query(String spanId, String pool, long startMs, long endMs) {
        return queryOn(spanId, pool, DATABASE, startMs, endMs);
    }

    private static SpanNode queryOn(String spanId, String pool, String database, long startMs, long endMs) {
        return queryAt(spanId, pool, database, at(startMs), endMs - startMs);
    }

    private static SpanNode queryAt(String spanId, String pool, String database, Instant start, long durationMs) {
        return node(spanId)
                .named("query")
                .kind(Span.Kind.CLIENT)
                .startTime(start)
                .durationMs(durationMs)
                .tags(Map.of("jdbc.datasource.name", database, "jdbc.datasource.pool", pool))
                .statement(new SqlStatement("select 1", null, List.of(), 0, false))
                .build();
    }

    private static final Map<String, String> OPEN_TELEMETRY_TAGS =
            Map.of("db.system.name", "postgresql", "db.namespace", DATABASE, "db.operation.name", "UPDATE");

    /** A statement as the default mode records it: the OpenTelemetry convention and the pool, no datasource name. */
    private static SpanNode otelQuery(String spanId, String pool, long startMs, long endMs) {
        Map<String, String> tags = new HashMap<>(OPEN_TELEMETRY_TAGS);
        tags.put("jdbc.datasource.pool", pool);
        return otelQueryTagged(spanId, tags, startMs, endMs);
    }

    /** A statement as the default mode records it without Hikari: only the OpenTelemetry convention, no pool. */
    private static SpanNode poollessOtelQuery(String spanId, long startMs, long endMs) {
        return otelQueryTagged(spanId, OPEN_TELEMETRY_TAGS, startMs, endMs);
    }

    private static SpanNode otelQueryTagged(String spanId, Map<String, String> tags, long startMs, long endMs) {
        return node(spanId)
                .named("UPDATE customer_order")
                .kind(Span.Kind.CLIENT)
                .startTime(at(startMs))
                .durationMs(endMs - startMs)
                .tags(tags)
                .statement(new SqlStatement("update customer_order set status = ?", null, List.of(), 0, false))
                .build();
    }

    /** A statement with no tags at all, which only its place in the tree ties to a pool. */
    private static SpanNode untaggedStatement(String spanId, long startMs, long endMs) {
        return node(spanId)
                .named("query")
                .kind(Span.Kind.CLIENT)
                .startTime(at(startMs))
                .durationMs(endMs - startMs)
                .statement(new SqlStatement("select 1", null, List.of(), 0, false))
                .build();
    }

    /** A span with no tags and no statement, which only its place in the tree ties to a pool. */
    private static SpanNode untaggedWork(String spanId, long startMs, long endMs) {
        return node(spanId)
                .named("work")
                .startTime(at(startMs))
                .durationMs(endMs - startMs)
                .build();
    }

    private static SpanNode call(String spanId, String name, Span.Kind kind, long startMs, long endMs) {
        return node(spanId)
                .named(name)
                .kind(kind)
                .startTime(at(startMs))
                .durationMs(endMs - startMs)
                .build();
    }

    private static Map<String, List<ConnectionHeldIssue>> in(SpanNode root) {
        return ConnectionHeld.in(tree(root).build(), THRESHOLD);
    }

    private static ConnectionHeldIssue issue(
            String spanId,
            String dataSource,
            long heldMs,
            long unusedMs,
            long thresholdMs,
            String message,
            String... callSpanIds) {
        return new ConnectionHeldIssue(
                IssueType.CONNECTION_HELD,
                IssueSeverity.WARNING,
                spanId,
                unusedMs,
                thresholdMs,
                IssueUnit.MS,
                message,
                dataSource,
                heldMs,
                unusedMs,
                List.of(callSpanIds));
    }

    /** A request to another service made while the transaction holds its connection. */
    private static SpanNode handlerWithACallInsideTheTransaction() {
        SpanNode post = node("post")
                .named("http post")
                .kind(Span.Kind.CLIENT)
                .startTime(at(10))
                .durationMs(811)
                .tags(Map.of("http.request.method", "POST"))
                .build();
        SpanNode connection = node("conn")
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .startTime(at(2))
                .durationMs(885)
                .tags(Map.of("jdbc.datasource.name", DATABASE, "jdbc.datasource.pool", "orders-db"))
                .events(List.of(new SpanEvent("acquired", at(4)), new SpanEvent("commit", at(880))))
                .build();
        return handler(
                887, connection, query("insert", "orders-db", 6, 8), post, query("update", "orders-db", 822, 824));
    }

    private static final String ORDERS_MESSAGE =
            "This connection of orders-db was held for 883 ms and unused for 814 ms"
                    + " at a stretch, during http post. No other request could use it.";

    @Test
    void aCallInsideTheTransactionIsNamed() {
        assertThat(in(handlerWithACallInsideTheTransaction()))
                .containsOnly(
                        entry("conn", List.of(issue("conn", "orders-db", 883, 814, 100, ORDERS_MESSAGE, "post"))));
    }

    @Test
    void aCallBeforeTheTransactionRaisesNothing() {
        SpanNode root = handler(
                830,
                call("slow-call", "http post", Span.Kind.CLIENT, 0, 800),
                connection("conn", "orders-db", 805, 830, 805),
                query("q1", "orders-db", 806, 829));

        assertThat(in(root)).isEmpty();
    }

    @Test
    void twoPoolsAreJudgedApart() {
        SpanNode root = handler(
                500,
                connectionOn("orders", "orders-db", "orders", 0, 400, 0),
                queryOn("o1", "orders-db", "orders", 0, 5),
                connectionOn("inventory", "inventory-db", "inventory", 10, 390, 10),
                queryOn("i1", "inventory-db", "inventory", 10, 390));

        assertThat(in(root))
                .containsOnly(
                        entry(
                                "orders",
                                List.of(
                                        issue(
                                                "orders",
                                                "orders-db",
                                                400,
                                                395,
                                                100,
                                                "This connection of orders-db was held for 400 ms and unused for 395 ms at a stretch."))));
    }

    @Test
    void anUnusedStretchWithoutACallEndsTheMessageAtAStretch() {
        SpanNode root = handler(300, connection("conn", "orders-db", 0, 300, 0), query("q1", "orders-db", 0, 10));

        assertThat(in(root).get("conn"))
                .containsExactly(issue(
                        "conn",
                        "orders-db",
                        300,
                        290,
                        100,
                        "This connection of orders-db was held for 300 ms and unused for 290 ms at a stretch."));
    }

    @Test
    void manySmallGapsStayQuiet() {
        SpanNode[] spans = new SpanNode[61];
        spans[0] = connection("conn", "orders-db", 0, 1500, 0);
        for (int i = 1; i < spans.length; i++) {
            spans[i] = query("q" + i, "orders-db", 25L * i, 25L * i + 5);
        }

        assertThat(in(handler(1500, spans))).isEmpty();
    }

    /** On a fast database most statements end within their millisecond, so they last 0 ms. */
    @Test
    void manySubMillisecondStatementsStayQuiet() {
        SpanNode[] spans = new SpanNode[601];
        spans[0] = connection("conn", "orders-db", 0, 300, 0);
        for (int i = 1; i < spans.length; i++) {
            spans[i] = queryAt("q" + i, "orders-db", DATABASE, T0.plusNanos(500_000L * (i - 1)), 0);
        }

        assertThat(in(handler(300, spans))).isEmpty();
    }

    @Test
    void aSendAfterTheCommitCounts() {
        SpanNode root = handler(
                200,
                connection("conn", "orders-db", 0, 157, 0),
                query("q1", "orders-db", 0, 10),
                call("send", "orders send", Span.Kind.PRODUCER, 12, 156));

        assertThat(in(root).get("conn"))
                .containsExactly(issue(
                        "conn",
                        "orders-db",
                        157,
                        147,
                        100,
                        "This connection of orders-db was held for 157 ms and unused for 147 ms at a stretch,"
                                + " during orders send. No other request could use it.",
                        "send"));
    }

    @Test
    void aShortSendAfterTheCommitRaisesNothing() {
        SpanNode root = handler(
                200,
                connection("conn", "orders-db", 0, 26, 0),
                query("q1", "orders-db", 0, 10),
                call("send", "orders send", Span.Kind.PRODUCER, 12, 25));

        assertThat(in(root)).isEmpty();
    }

    @Test
    void samePoolWorkOnAnotherConnectionHidesTheGap() {
        SpanNode root = handler(
                500,
                connection("first", "orders-db", 0, 500, 0),
                query("q1", "orders-db", 0, 5),
                connection("second", "orders-db", 5, 495, 5),
                query("q2", "orders-db", 5, 495));

        assertThat(in(root)).isEmpty();
    }

    @Test
    void theLongestOverlappingCallIsNamed() {
        SpanNode root = handler(
                1000,
                connection("conn", "orders-db", 0, 1000, 0),
                query("q1", "orders-db", 0, 10),
                query("q2", "orders-db", 990, 1000),
                call("get", "http get", Span.Kind.CLIENT, 100, 300),
                call("post", "http post", Span.Kind.CLIENT, 250, 700));

        assertThat(in(root).get("conn"))
                .containsExactly(issue(
                        "conn",
                        "orders-db",
                        1000,
                        980,
                        100,
                        "This connection of orders-db was held for 1000 ms and unused for 980 ms at a stretch,"
                                + " during http post. No other request could use it.",
                        "get",
                        "post"));
    }

    @Test
    void aCallThatOnlyTouchesTheStretchIsNotNamed() {
        SpanNode root = handler(
                300,
                connection("conn", "orders-db", 0, 300, 0),
                query("q1", "orders-db", 0, 10),
                call("before", "http get", Span.Kind.CLIENT, 0, 10));

        assertThat(in(root).get("conn"))
                .containsExactly(issue(
                        "conn",
                        "orders-db",
                        300,
                        290,
                        100,
                        "This connection of orders-db was held for 300 ms and unused for 290 ms at a stretch."));
    }

    @Test
    void theCallsAreListedEarliestStartFirst() {
        SpanNode root = handler(
                300,
                connection("conn", "orders-db", 0, 300, 0),
                query("q1", "orders-db", 0, 10),
                call("late", "http post", Span.Kind.CLIENT, 200, 290),
                call("early", "http get", Span.Kind.CLIENT, 50, 100));

        assertThat(in(root).get("conn"))
                .extracting(ConnectionHeldIssue::callSpanIds)
                .containsExactly(List.of("early", "late"));
    }

    @Test
    void ofCallsWithEqualOverlapTheEarliestIsNamed() {
        SpanNode root = handler(
                300,
                connection("conn", "orders-db", 0, 300, 0),
                query("q1", "orders-db", 0, 10),
                call("first", "http get", Span.Kind.CLIENT, 50, 100),
                call("second", "http post", Span.Kind.CLIENT, 150, 200));

        assertThat(in(root).get("conn"))
                .extracting(ConnectionHeldIssue::message)
                .containsExactly("This connection of orders-db was held for 300 ms and unused for 290 ms at a stretch,"
                        + " during http get. No other request could use it.");
    }

    @Test
    void theFirstAcquiredEventStartsTheHold() {
        SpanNode connection = node("conn")
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .startTime(at(0))
                .durationMs(300)
                .tags(Map.of("jdbc.datasource.name", DATABASE, "jdbc.datasource.pool", "orders-db"))
                .events(List.of(new SpanEvent("acquired", at(0)), new SpanEvent("acquired", at(150))))
                .build();

        assertThat(in(handler(300, connection)).get("conn"))
                .extracting(ConnectionHeldIssue::heldMs)
                .containsExactly(300L);
    }

    @Test
    void aStatementAfterTheConnectionEndedDoesNotLengthenTheStretch() {
        SpanNode root = handler(
                600,
                connection("conn", "orders-db", 0, 300, 0),
                query("q1", "orders-db", 0, 10),
                query("q2", "orders-db", 500, 510));

        assertThat(in(root).get("conn"))
                .extracting(ConnectionHeldIssue::unusedMs)
                .containsExactly(290L);
    }

    @Test
    void usesRecordedOutOfOrderAreMeasuredInTimeOrder() {
        SpanNode root = handler(
                300,
                connection("conn", "orders-db", 0, 300, 0),
                query("q2", "orders-db", 200, 300),
                query("q1", "orders-db", 0, 10));

        assertThat(in(root).get("conn"))
                .extracting(ConnectionHeldIssue::unusedMs)
                .containsExactly(190L);
    }

    @Test
    void anUntaggedSpanUnderTheConnectionIsUse() {
        assertThat(in(handler(500, connection("conn", "orders-db", 0, 500, 0, untaggedWork("w", 0, 500)))))
                .isEmpty();
    }

    @Test
    void anUntaggedSpanUnderAnotherConnectionOfThePoolHidesTheGap() {
        SpanNode root = handler(
                500,
                connection("first", "orders-db", 0, 500, 0),
                query("q1", "orders-db", 0, 5),
                connection("second", "orders-db", 5, 495, 5, untaggedWork("w", 5, 495)));

        assertThat(in(root)).isEmpty();
    }

    /** With neither pool nor datasource name tagged, a connection shares no uses with the others. */
    @Test
    void aConnectionWithoutAPoolIsUsedByWhatRunsUnderItAndStatementsOfAnUnknownPool() {
        SpanNode connection = node("conn")
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .startTime(at(0))
                .durationMs(300)
                .tags(Map.of("jdbc.datasource.driver", "org.postgresql.Driver"))
                .events(List.of(new SpanEvent("acquired", at(0))))
                .children(List.of(untaggedWork("w", 0, 150)))
                .build();

        assertThat(in(handler(300, connection, poollessOtelQuery("update", 150, 300))))
                .isEmpty();
    }

    @Test
    void aTruncatedTraceRaisesNothing() {
        TraceTree truncated = tree(null)
                .orphans(List.of(handlerWithACallInsideTheTransaction()))
                .truncated(true)
                .build();

        assertThat(ConnectionHeld.in(truncated, THRESHOLD)).isEmpty();
        assertThat(ConnectionHeld.in(
                        tree(null)
                                .orphans(List.of(handlerWithACallInsideTheTransaction()))
                                .build(),
                        THRESHOLD))
                .containsOnlyKeys("conn");
    }

    @Test
    void noAcquiredEventRaisesNothing() {
        SpanNode connection = node("conn")
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .startTime(at(0))
                .durationMs(500)
                .tags(Map.of("jdbc.datasource.name", DATABASE, "jdbc.datasource.pool", "orders-db"))
                .build();

        assertThat(in(handler(500, connection))).isEmpty();
    }

    @Test
    void aConnectionWithoutAStartTimeRaisesNothing() {
        SpanNode connection = node("conn")
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .durationMs(500)
                .tags(Map.of("jdbc.datasource.name", DATABASE, "jdbc.datasource.pool", "orders-db"))
                .events(List.of(new SpanEvent("acquired", at(0))))
                .build();

        assertThat(in(handler(500, connection))).isEmpty();
    }

    @Test
    void justUnderTheThresholdRaisesNothing() {
        assertThat(in(handler(200, connection("conn", "orders-db", 0, 200, 0), query("q1", "orders-db", 0, 101))))
                .isEmpty();
    }

    @Test
    void atTheThresholdRaises() {
        assertThat(in(handler(200, connection("conn", "orders-db", 0, 200, 0), query("q1", "orders-db", 0, 100))))
                .containsOnlyKeys("conn");
    }

    @Test
    void statementsUnderTheConnectionCountAsUse() {
        assertThat(in(handler(500, connection("conn", "orders-db", 0, 500, 0, untaggedStatement("q1", 0, 500)))))
                .isEmpty();
    }

    @Test
    void statementsDeeperInTheTreeCountAsUse() {
        SpanNode repository = node("repo")
                .named("PersonRepository.findAll")
                .startTime(at(0))
                .durationMs(500)
                .children(List.of(untaggedStatement("q1", 0, 500)))
                .build();

        assertThat(in(handler(500, connection("conn", "orders-db", 0, 500, 0, repository))))
                .isEmpty();
    }

    @Test
    void aResultSetCountsAsUse() {
        SpanNode resultSet = node("rs")
                .named("result-set")
                .kind(Span.Kind.CLIENT)
                .startTime(at(0))
                .durationMs(500)
                .tags(Map.of(
                        "jdbc.datasource.name", DATABASE, "jdbc.datasource.pool", "orders-db", "jdbc.row-count", "1"))
                .build();

        assertThat(in(handler(500, connection("conn", "orders-db", 0, 500, 0), resultSet)))
                .isEmpty();
    }

    @Test
    void aRedisCommandIsACallNotUse() {
        SpanNode get = node("get")
                .named("GET")
                .kind(Span.Kind.CLIENT)
                .startTime(at(50))
                .durationMs(200)
                .tags(Map.of("db.system", "redis"))
                .build();
        SpanNode root = handler(300, connection("conn", "orders-db", 0, 300, 0), query("q1", "orders-db", 0, 5), get);

        assertThat(in(root).get("conn"))
                .containsExactly(issue(
                        "conn",
                        "orders-db",
                        300,
                        295,
                        100,
                        "This connection of orders-db was held for 300 ms and unused for 295 ms at a stretch,"
                                + " during GET. No other request could use it.",
                        "get"));
    }

    @Test
    void thePoolWaitIsNotHeld() {
        assertThat(in(handler(1000, connection("conn", "orders-db", 0, 1000, 200)))
                        .get("conn"))
                .containsExactly(issue(
                        "conn",
                        "orders-db",
                        800,
                        800,
                        100,
                        "This connection of orders-db was held for 800 ms and unused for 800 ms at a stretch."));
    }

    @Test
    void aConnectionWithoutADataSourceNameSaysThisConnection() {
        SpanNode connection = node("conn")
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .startTime(at(0))
                .durationMs(300)
                .tags(Map.of("jdbc.datasource.pool", "HikariPool-1"))
                .events(List.of(new SpanEvent("acquired", at(0))))
                .build();

        assertThat(in(handler(300, connection)).get("conn"))
                .containsExactly(issue(
                        "conn",
                        null,
                        300,
                        300,
                        100,
                        "This connection was held for 300 ms and unused for 300 ms at a stretch."));
    }

    @Test
    void samePoolQueriesOnAnotherConnectionHideTheGapInTheDefaultMode() {
        SpanNode root = handler(
                500,
                connection("first", "orders-db", 0, 500, 0),
                otelQuery("q1", "orders-db", 0, 5),
                connection("second", "orders-db", 5, 495, 5),
                otelQuery("q2", "orders-db", 5, 495));

        assertThat(in(root)).isEmpty();
    }

    @Test
    void anOtherPoolQueryIsNeverTheCall() {
        SpanNode root = handler(
                400,
                connection("orders", "orders-db", 0, 400, 0),
                otelQuery("o1", "orders-db", 0, 5),
                connection("inventory", "inventory-db", 10, 390, 10),
                otelQuery("i1", "inventory-db", 10, 390));

        assertThat(in(root).get("orders"))
                .containsExactly(issue(
                        "orders",
                        "orders-db",
                        400,
                        395,
                        100,
                        "This connection of orders-db was held for 400 ms and unused for 395 ms at a stretch."));
    }

    @Test
    void anUntaggedStatementUnderAnotherConnectionOfThePoolHidesTheGap() {
        SpanNode root = handler(
                500,
                connection("first", "orders-db", 0, 500, 0),
                query("q1", "orders-db", 0, 5),
                connection("second", "orders-db", 5, 495, 5, untaggedStatement("q2", 5, 495)));

        assertThat(in(root)).isEmpty();
    }

    /** The default mode's statement span carries the pool but no datasource name, and no result-set follows an UPDATE. */
    @Test
    void aStatementBesideItsConnectionIsUseInTheDefaultMode() {
        SpanNode root =
                handler(500, connection("conn", "orders-db", 0, 500, 0), otelQuery("update", "orders-db", 5, 495));

        assertThat(in(root)).isEmpty();
    }

    /** Without Hikari, datasource-micrometer tags no pool on the default mode's statement. */
    @Test
    void aStatementWithoutAPoolIsUseOfAConnectionWithoutHikari() {
        SpanNode connection = node("conn")
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .startTime(at(0))
                .durationMs(320)
                .tags(Map.of("jdbc.datasource.name", DATABASE))
                .events(List.of(new SpanEvent("acquired", at(0))))
                .build();

        assertThat(in(handler(320, connection, poollessOtelQuery("update", 5, 315))))
                .isEmpty();
    }

    @Test
    void poolsOnSameNamedDatabasesStayApart() {
        SpanNode root = handler(
                500,
                connection("primary", "primary-db", 0, 400, 0),
                query("p1", "primary-db", 0, 5),
                connection("replica", "replica-db", 10, 390, 10),
                query("r1", "replica-db", 10, 390));

        assertThat(in(root))
                .containsOnly(
                        entry(
                                "primary",
                                List.of(
                                        issue(
                                                "primary",
                                                "primary-db",
                                                400,
                                                395,
                                                100,
                                                "This connection of primary-db was held for 400 ms and unused for 395 ms at a stretch."))));
    }

    /** A pool name Hikari generated is no display name, but it still tells its pool from the others. */
    @Test
    void generatedPoolNamesStillSeparatePools() {
        SpanNode root = handler(
                500,
                connection("first", "HikariPool-1", 0, 400, 0),
                query("q1", "HikariPool-1", 0, 5),
                connection("second", "HikariPool-2", 10, 390, 10),
                query("q2", "HikariPool-2", 10, 390));

        assertThat(in(root))
                .containsOnly(entry(
                        "first",
                        List.of(issue(
                                "first",
                                DATABASE,
                                400,
                                395,
                                100,
                                "This connection of test was held for 400 ms and unused for 395 ms at a stretch."))));
    }
}
