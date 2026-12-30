package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.asyncTask;
import static org.peekaboot.backend.testsupport.Spans.jdbcConnection;
import static org.peekaboot.backend.testsupport.Spans.span;

import io.micrometer.tracing.Span;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.analysis.IssueDetector;
import org.peekaboot.backend.analysis.SpanWalk;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.TraceIssue;
import org.peekaboot.backend.domain.trace.TraceSummary;
import org.peekaboot.backend.domain.trace.TraceTree;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.testsupport.TraceDatas;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.event.SpanData;

/** The counts, the type and the request {@link TraceTreeMapper} reads off a trace for its summary. */
class TraceTreeMapperTest extends TraceTreeMapperTestBase {

    @Test
    void calculatesTheTraceSummary() {
        // A trace with DB queries and HTTP calls
        var root = span("root")
                .named("GET /api/users")
                .kind(Span.Kind.SERVER)
                .at(0, 200)
                .tags(Map.of("http.method", "GET"))
                .build();
        var dbQuery1 = span("db1")
                .parent("root")
                .named("SELECT users")
                .kind(Span.Kind.CLIENT)
                .at(10, 50)
                .tags(Map.of("db.system", "postgresql"))
                .build();
        var dbQuery2 = span("db2")
                .parent("root")
                .named("SELECT roles")
                .kind(Span.Kind.CLIENT)
                .at(70, 30)
                .tags(Map.of("db.type", "sql"))
                .build();
        var httpCall = span("http1")
                .parent("root")
                .named("GET /external")
                .kind(Span.Kind.CLIENT)
                .at(110, 60)
                .tags(Map.of("http.url", "http://external.com"))
                .build();

        var traceData = TraceDatas.of("trace1", root, dbQuery1, dbQuery2, httpCall);
        TraceTree result = map(mapper, traceData);
        assertThat(result.spanCount()).isEqualTo(4);
        assertThat(result.queries().count()).isEqualTo(2);
        assertThat(result.queries().totalDurationMs()).isEqualTo(80L); // 50 + 30
    }

    @Test
    void calculatesTheTraceSummaryFromJdbcQueryTags() {
        // A trace with datasource-proxy/Micrometer style jdbc.query tags
        var root = span("root")
                .named("http get /")
                .kind(Span.Kind.SERVER)
                .at(0, 100)
                .tags(Map.of("http.method", "GET"))
                .build();
        var connection = jdbcConnection("conn").parent("root").at(10, 50).build();
        var query = span("query")
                .parent("root")
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(20, 30)
                .tags(Map.of("jdbc.query[0]", "SELECT * FROM users"))
                .build();
        var resultSet = span("rs")
                .parent("root")
                .named("result-set")
                .kind(Span.Kind.CLIENT)
                .at(55, 5)
                .tags(Map.of("jdbc.row-count", "10"))
                .build();

        var traceData = TraceDatas.of("trace1", root, connection, query, resultSet);
        TraceTree result = map(mapper, traceData);

        // Only the query span with jdbc.query* tag should be counted, not connection or result-set
        assertThat(result.queries().count()).isEqualTo(1);
        assertThat(result.queries().totalDurationMs()).isEqualTo(30L);
    }

    /**
     * One predicate, {@link DbSpans#isSqlQuery}, decides what a query is for the summary count,
     * for the Queries tab and for the issue detector's per-span children count - so a trace
     * mixing every span shape the JDBC instrumentations emit reports one number, not three.
     */
    @Test
    void countsExactlyTheSpansTheQueriesTabListsAndTheIssueDetectorInspects() {
        var root = span("root")
                .named("GET /orders")
                .kind(Span.Kind.SERVER)
                .at(0, 200)
                .build();
        var otelQuery = span("q1")
                .parent("root")
                .named("SELECT orders")
                .kind(Span.Kind.CLIENT)
                .at(10, 20)
                .tags(Map.of("db.query.text", "select * from orders", "db.system.name", "h2"))
                .build();
        var proxyQuery = span("q2")
                .parent("root")
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(40, 20)
                .tags(Map.of("jdbc.query[0]", "select * from lines"))
                .build();
        var untaggedStatement = span("q3")
                .parent("root")
                .named("SELECT users")
                .kind(Span.Kind.CLIENT)
                .at(70, 20)
                .tags(Map.of("db.system", "h2"))
                .build();
        var connection = jdbcConnection("conn").parent("root").at(5, 100).build();
        var resultSet = span("rs")
                .parent("root")
                .named("result-set")
                .kind(Span.Kind.CLIENT)
                .at(60, 5)
                .tags(Map.of("jdbc.row-count", "3"))
                .build();
        var serverWithDbTag = span("srv")
                .parent("root")
                .named("handle")
                .kind(Span.Kind.SERVER)
                .at(90, 5)
                .tags(Map.of("db.statement", "SELECT 1"))
                .build();
        var httpCall = span("http")
                .parent("root")
                .named("GET /ext")
                .kind(Span.Kind.CLIENT)
                .at(100, 50)
                .tags(Map.of("http.url", "http://x"))
                .build();
        var traceData = TraceDatas.of(
                "trace1",
                root,
                otelQuery,
                proxyQuery,
                untaggedStatement,
                connection,
                resultSet,
                serverWithDbTag,
                httpCall);

        TraceTree result = map(mapper, traceData);
        int queriesListed = new QueryExtractor()
                .extract(
                        traceData,
                        mapper.served(traceData, stackTraces, SystemCatalogues.NONE.perRequest())
                                .queries())
                .size();
        // the statements the tree nests under their connection count for its parent, as RepeatedQueries reads them
        long queryNodes = result.rootSpan().children().stream()
                .flatMap(child -> DbSpans.isConnection(child) ? child.children().stream() : Stream.of(child))
                .filter(DbSpans::isSqlQuery)
                .count();

        assertThat(result.queries().count()).isEqualTo(3);
        assertThat(queriesListed).isEqualTo(result.queries().count());
        assertThat(queryNodes).isEqualTo(result.queries().count());
    }

    /**
     * The span and error counts cover async spans too, so a failure in background work keeps
     * the trace's status consistent with its place in the Errors bucket.
     */
    @Test
    void theSpanCountIncludesAsyncSpans() {
        var root = span("root").kind(Span.Kind.SERVER).at(0, 50).build();
        var async = asyncTask("async").parent("root").at(40, 240_000).build();

        var traceData = TraceDatas.of("trace1", root, async);

        TraceTree result = map(mapper, traceData);

        assertThat(result.spanCount()).isEqualTo(2);
    }

    /** What the span cap evicted could have used a connection, so the tree says spans are missing. */
    @Test
    void aTraceTheSpanCapCutIsTruncated() {
        var root = span("root").kind(Span.Kind.SERVER).at(0, 50).build();
        var child = span("child").parent("root").at(10, 20).build();

        assertThat(map(mapper, TraceDatas.of("trace1", root, child)).truncated())
                .isFalse();
        assertThat(map(mapper, TraceDatas.capped("trace1", 1, root, child)).truncated())
                .isTrue();
    }

    @Test
    void aSubtreeOfATraceTheSpanCapCutIsTruncated() {
        var root = span("root").kind(Span.Kind.SERVER).at(0, 50).build();
        var async = asyncTask("async").parent("root").at(40, 1_000).build();
        var deep = span("deep").parent("async").at(100, 200).build();

        assertThat(mapSubtree(mapper, TraceDatas.of("trace1", root, async, deep), "async")
                        .truncated())
                .isFalse();
        assertThat(mapSubtree(mapper, TraceDatas.capped("trace1", 2, root, async, deep), "async")
                        .truncated())
                .isTrue();
    }

    /** {@code RootActionTypesTest} holds the classification itself. */
    @Test
    void theTreeCarriesTheTypeItsRootClassifiesAs() {
        var rootSpan = span("root")
                .named("task orderReconciler.reconcileOrders")
                .at(0, 100)
                .tags(Map.of(
                        "code.function", "reconcileOrders",
                        "code.namespace", "org.peekaboot.testingapp.order.OrderReconciler"))
                .build();

        TraceTree result = map(mapper, TraceDatas.of("trace1", rootSpan));

        assertThat(result.rootActionType()).isEqualTo(RootActionType.SCHEDULED_JOB);
    }

    /**
     * The names Spring Boot's own server-request observation puts on the root span - the
     * only ones a default Boot application ever produces. {@code uri} is the route pattern;
     * {@code http.url} carries the request URI and is the path worth showing.
     */
    @Test
    void extractsRequestSummaryFromSpringsDefaultObservationTags() {
        var root = span("root")
                .named("http get /api/users/{id}")
                .kind(Span.Kind.SERVER)
                .at(0, 100)
                .tags(Map.of(
                        "method", "GET",
                        "uri", "/api/users/{id}",
                        "status", "200",
                        "outcome", "SUCCESS",
                        "exception", "none",
                        "http.url", "/api/users/42"))
                .build();

        var traceData = TraceDatas.of("trace1", root);

        TraceTree result = map(mapper, traceData);

        assertThat(result.request())
                .isEqualTo(new TraceSummary.Request("GET", "/api/users/{id}", "/api/users/42", 200));
        assertThat(result.rootActionType()).isEqualTo(RootActionType.HTTP_REQUEST);
    }

    @Test
    void theRequestNamesTheMatchedRoute() {
        var root = span("root")
                .named("http get /persons/{id}")
                .kind(Span.Kind.SERVER)
                .at(0, 10)
                .tag("http.request.method", "GET")
                .tag("http.route", "/persons/{id}")
                .tag("url.path", "/persons/7")
                .tag("http.response.status_code", "200")
                .build();

        TraceTree result = map(mapper, TraceDatas.of("trace1", root));

        assertThat(result.request()).isEqualTo(new TraceSummary.Request("GET", "/persons/{id}", "/persons/7", 200));
    }

    /**
     * A handler that holds a connection for its whole transaction is the slow span, not the connection it
     * held, whether the statement is recorded beside the connection or under it.
     */
    @ParameterizedTest
    @ValueSource(strings = {"handler", "conn"})
    void aSlowTransactionIsTheHandlersTimeNotItsConnections(String insertParentId) {
        var root = span("root")
                .named("http post /owners")
                .kind(Span.Kind.SERVER)
                .at(0, 150)
                .build();
        var handler = span("handler")
                .parent("root")
                .named("spring.handler")
                .at(0, 141)
                .build();
        var connection = jdbcConnection("conn")
                .parent("handler")
                .at(3, 138)
                .events(List.of(
                        new SpanData.Event("acquired", Instant.EPOCH.plusMillis(7)),
                        new SpanData.Event("commit", Instant.EPOCH.plusMillis(140))))
                .build();
        var insert = span("insert")
                .parent(insertParentId)
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(100, 1)
                .tag("jdbc.query[0]", "insert into owners values (?)")
                .tag("jdbc.datasource.name", "dataSource")
                .tag("jdbc.datasource.pool", "HikariPool-1")
                .build();
        PeekabootTracingProperties properties = new PeekabootTracingProperties();

        TraceTree judged = new IssueDetector(properties)
                .detectIssues(map(mapper, TraceDatas.of("trace1", root, handler, connection, insert)));
        TraceSummary summary =
                new TraceSummaries(properties).of(judged, new TraceFacts(false, List.of(), List.of(), 0, 0));

        SpanNode judgedHandler = judged.rootSpan().children().getFirst();
        SpanNode judgedConnection = judgedHandler.children().getFirst();
        assertThat(judgedHandler.selfMs()).isEqualTo(135);
        assertThat(judgedHandler.issues()).extracting(TraceIssue::type).containsExactly(IssueType.SLOW);
        assertThat(judgedConnection.spanId()).isEqualTo("conn");
        assertThat(judgedConnection.selfMs()).isEqualTo(5);
        assertThat(judgedConnection.issues()).isEmpty();
        assertThat(summary.hotspots())
                .first()
                .extracting(TraceSummary.Hotspot::spanId)
                .isEqualTo("handler");
    }

    @Test
    void aLoopOfQueriesIsRepeatedWhetherTheConnectionsSitBesideOrAboveThem() {
        assertThat(repeatedQueryIssuesOfLoop(false)).hasSize(1);
        assertThat(repeatedQueryIssuesOfLoop(true)).isEqualTo(repeatedQueryIssuesOfLoop(false));
    }

    /** Five connections, each serving one query that is the connection's child when {@code nested}. */
    private List<TraceIssue> repeatedQueryIssuesOfLoop(boolean nested) {
        var root = span("root")
                .named("http get /persons")
                .kind(Span.Kind.SERVER)
                .at(0, 100)
                .build();
        var handler = span("handler")
                .parent("root")
                .named("spring.handler")
                .at(0, 100)
                .build();
        List<SpanData> spans = new ArrayList<>(List.of(root, handler));
        for (int i = 1; i <= 5; i++) {
            spans.add(jdbcConnection("c" + i).parent("handler").at(i * 10L, 5).build());
            spans.add(span("q" + i)
                    .parent(nested ? "c" + i : "handler")
                    .named("query")
                    .kind(Span.Kind.CLIENT)
                    .at(i * 10L + 1, 3)
                    .tag("jdbc.query[0]", "select * from person where id = " + i)
                    .build());
        }

        TraceTree judged = new IssueDetector(new PeekabootTracingProperties())
                .detectIssues(map(mapper, TraceDatas.of("trace1", spans.toArray(SpanData[]::new))));
        return SpanWalk.subtree(judged.rootSpan()).stream()
                .flatMap(span -> span.issues().stream())
                .filter(issue -> issue.type() == IssueType.REPEATED_QUERY)
                .toList();
    }
}
