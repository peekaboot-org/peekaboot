package org.peekaboot.backend.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.domain.trace.CallType.APP_CODE;
import static org.peekaboot.backend.domain.trace.CallType.BACKGROUND;
import static org.peekaboot.backend.domain.trace.CallType.DATA_STORE;
import static org.peekaboot.backend.domain.trace.CallType.INCOMING;
import static org.peekaboot.backend.domain.trace.CallType.MESSAGING;
import static org.peekaboot.backend.domain.trace.CallType.OUTGOING;
import static org.peekaboot.backend.domain.trace.CallType.SQL;

import io.micrometer.tracing.Span;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.testsupport.Spans;
import org.peekaboot.backend.tracing.event.SpanData;

/** Tag shapes are the ones the testing app's real clients produced, recorded in {@code CallSpansContract}. */
class CallTypesTest {

    private static final Map<String, String> NO_TAGS = Map.of();

    @ParameterizedTest
    @MethodSource("grid")
    void classifiesTheSpan(
            Span.Kind kind, String name, Map<String, String> tags, boolean asyncEntry, CallType expected) {
        SpanData span = Spans.span("s1").named(name).kind(kind).tags(tags).build();

        assertThat(CallTypes.of(span, asyncEntry)).isEqualTo(expected);
    }

    /** {@code @WithSpan} and other method instrumentation put the same pair on an ordinary method span. */
    @Test
    void aSpanWithTheScheduledTaskPairBelowTheRootIsAppCode() {
        SpanData span = Spans.span("s2")
                .parent("s1")
                .named("OrderService.place")
                .tags(Map.of("code.function", "place", "code.namespace", "com.acme.OrderService"))
                .build();

        assertThat(CallTypes.of(span, false)).isEqualTo(APP_CODE);
    }

    static Stream<Arguments> grid() {
        return Stream.concat(messagingIncomingStoreAndSqlRows(), outgoingBackgroundAndAppCodeRows());
    }

    private static Stream<Arguments> messagingIncomingStoreAndSqlRows() {
        return Stream.of(
                row(
                        "consumerWithMessagingTagsIsMessagingNotIncoming",
                        Span.Kind.CONSUMER,
                        "orders.placed process",
                        Map.of("messaging.system", "kafka", "messaging.operation", "process"),
                        false,
                        MESSAGING),
                row(
                        "producerIsMessaging",
                        Span.Kind.PRODUCER,
                        "orders.placed send",
                        Map.of("messaging.system", "kafka", "messaging.destination.name", "orders.placed"),
                        false,
                        MESSAGING),
                row(
                        "serverWithMessagingTagsIsMessaging",
                        Span.Kind.SERVER,
                        "listener",
                        Map.of("messaging.system", "kafka", "messaging.source.name", "orders.placed"),
                        false,
                        MESSAGING),
                row(
                        "kindlessWithMessagingTagsIsMessaging",
                        null,
                        "orders process",
                        Map.of("messaging.system", "kafka", "messaging.destination.name", "orders"),
                        false,
                        MESSAGING),
                row(
                        "serverIsIncoming",
                        Span.Kind.SERVER,
                        "http get /orders",
                        Map.of("method", "GET", "uri", "/orders", "http.url", "/orders"),
                        false,
                        INCOMING),
                row(
                        "serverUnderOpenTelemetryConventionsIsIncoming",
                        Span.Kind.SERVER,
                        "http get /orders",
                        Map.of("http.request.method", "GET", "url.path", "/orders", "http.route", "/orders"),
                        false,
                        INCOMING),
                row(
                        "redisIsADataStoreUnderDbSystem",
                        Span.Kind.CLIENT,
                        "get",
                        Map.of("db.system", "redis", "db.operation", "GET", "peer.service", "Redis"),
                        false,
                        DATA_STORE),
                row(
                        "redisIsADataStoreUnderDbSystemName",
                        Span.Kind.CLIENT,
                        "get",
                        Map.of("db.system.name", "redis", "db.operation.name", "GET"),
                        false,
                        DATA_STORE),
                row(
                        "aMongoDbClientIsADataStore",
                        Span.Kind.CLIENT,
                        "find",
                        Map.of("db.system", "mongodb", "db.operation", "find", "db.mongodb.collection", "people"),
                        false,
                        DATA_STORE),
                row(
                        "aCassandraClientIsADataStore",
                        Span.Kind.CLIENT,
                        "SELECT",
                        Map.of("db.system", "cassandra", "db.operation", "SELECT"),
                        false,
                        DATA_STORE),
                row(
                        "peerServiceAloneIsNotADataStore",
                        Span.Kind.CLIENT,
                        "call",
                        Map.of("peer.service", "Redis"),
                        false,
                        OUTGOING),
                row(
                        "jdbcStatementIsSqlUnderOpenTelemetry",
                        Span.Kind.CLIENT,
                        "SELECT stock",
                        Map.of("db.system.name", "mysql", "db.query.text", "select 1", "server.address", "localhost"),
                        false,
                        SQL),
                row(
                        "jdbcStatementIsSqlInPlainMode",
                        Span.Kind.CLIENT,
                        "query",
                        Map.of("jdbc.query[0]", "select 1", "jdbc.datasource.pool", "orders-db"),
                        false,
                        SQL),
                row(
                        "connectionSpanIsSql",
                        Span.Kind.CLIENT,
                        "connection",
                        Map.of("jdbc.datasource.name", "test", "jdbc.datasource.pool", "inventory-db"),
                        false,
                        SQL),
                row(
                        "resultSetSpanIsSql",
                        Span.Kind.CLIENT,
                        "result-set",
                        Map.of("jdbc.row-count", "3", "jdbc.datasource.pool", "inventory-db"),
                        false,
                        SQL),
                row(
                        "generatedKeysSpanIsSql",
                        Span.Kind.CLIENT,
                        "generated-keys",
                        Map.of(
                                "jdbc.generated-keys",
                                "[1]",
                                "jdbc.datasource.name",
                                "test",
                                "peer.service",
                                "sample_app_db"),
                        false,
                        SQL));
    }

    private static Stream<Arguments> outgoingBackgroundAndAppCodeRows() {
        return Stream.of(
                row(
                        "outgoingHttpIsOutgoing",
                        Span.Kind.CLIENT,
                        "http get",
                        Map.of(
                                "http.url",
                                "http://localhost:8080/anything",
                                "method",
                                "GET",
                                "client.name",
                                "localhost"),
                        false,
                        OUTGOING),
                row("unknownClientIsOutgoing", Span.Kind.CLIENT, "something", NO_TAGS, false, OUTGOING),
                row(
                        "rpcClientIsOutgoing",
                        Span.Kind.CLIENT,
                        "grpc call",
                        Map.of("rpc.system", "grpc", "rpc.service", "Greeter"),
                        false,
                        OUTGOING),
                row(
                        "databaseNamedClientWithoutDbTagsIsOutgoing",
                        Span.Kind.CLIENT,
                        "database call",
                        Map.of("peer.service", "orders"),
                        false,
                        OUTGOING),
                row(
                        "scheduledTaskRootIsBackground",
                        null,
                        "tasks.scheduled.execution",
                        Map.of("code.function", "run", "code.namespace", "com.acme.Job"),
                        false,
                        BACKGROUND),
                row("asyncEntryFlagIsBackground", null, "task", NO_TAGS, true, BACKGROUND),
                row(
                        "aClientThatStartsAnAsyncSubtreeIsStillOutgoing",
                        Span.Kind.CLIENT,
                        "http get",
                        Map.of("http.url", "http://localhost:8080/anything", "method", "GET"),
                        true,
                        OUTGOING),
                row(
                        "markedAsyncSpanIsBackground",
                        null,
                        "async task",
                        Map.of("peekaboot.async", "true"),
                        false,
                        BACKGROUND),
                row("nullKindWithNoTagsIsAppCode", null, "op", NO_TAGS, false, APP_CODE),
                row(
                        "internalMvcHandlerIsAppCode",
                        null,
                        "OrderController#place",
                        Map.of("method", "POST", "uri", "/orders", "class", "OrderController"),
                        false,
                        APP_CODE));
    }

    private static Arguments row(
            String name,
            Span.Kind kind,
            String spanName,
            Map<String, String> tags,
            boolean asyncEntry,
            CallType expected) {
        return Arguments.of(Named.of(name, kind), spanName, tags, asyncEntry, expected);
    }
}
