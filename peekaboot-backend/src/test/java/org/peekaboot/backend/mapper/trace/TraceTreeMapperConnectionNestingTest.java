package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.peekaboot.backend.testsupport.Spans.asyncTask;
import static org.peekaboot.backend.testsupport.Spans.span;

import io.micrometer.tracing.Span;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.analysis.IssueDetector;
import org.peekaboot.backend.domain.trace.ConnectionHeldIssue;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.RepeatedQueryIssue;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.TraceIssue;
import org.peekaboot.backend.domain.trace.TraceSummary;
import org.peekaboot.backend.domain.trace.TraceTree;
import org.peekaboot.backend.testsupport.Spans.SpanBuilder;
import org.peekaboot.backend.testsupport.TraceDatas;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceData;

/**
 * The tree served for JDBC spans recorded beside their connection, the way datasource-micrometer before 1.5.2
 * records them, against the same work recorded under the connection, the way the fixed library does. Both read the
 * same; the numbers a trace reports are those of the recorded spans.
 */
class TraceTreeMapperConnectionNestingTest extends TraceTreeMapperTestBase {

    private static final PeekabootTracingProperties PROPERTIES = new PeekabootTracingProperties();

    private static final IssueDetector DETECTOR = new IssueDetector(PROPERTIES);

    private static final TraceSummaries SUMMARIES = new TraceSummaries(PROPERTIES);

    private static final List<String> LINE_READS = List.of("line-1", "line-2", "line-3", "line-4", "line-5");

    private static SpanData.Event event(String name, long atMs) {
        return new SpanData.Event(name, Instant.EPOCH.plusMillis(atMs));
    }

    private static SpanBuilder connection(String spanId) {
        return span(spanId)
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .at(100, 800)
                .events(List.of(event("acquired", 110), event("commit", 880)))
                .tag("jdbc.datasource.name", "test")
                .tag("jdbc.datasource.pool", "orders-db")
                .tag("jdbc.datasource.driver", "org.postgresql.Driver");
    }

    /** A statement as the plain mode records it: the pool and the database tagged. */
    private static SpanBuilder statement(String spanId, String sql, long startMs, long durationMs) {
        return span(spanId)
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(startMs, durationMs)
                .tag("jdbc.query[0]", sql)
                .tag("jdbc.datasource.name", "test")
                .tag("jdbc.datasource.pool", "orders-db");
    }

    /**
     * A handler reading an order's lines one by one over one connection, a result set after the first, a failing
     * update, and a call to a partner while the connection sits unused. {@code jdbcParent} is the handler for the
     * shape the library records and the connection for the fixed one.
     */
    private static List<SpanData> orderWork(String handlerParent, String jdbcParent) {
        List<SpanData> spans = new ArrayList<>();
        for (int i = 0; i < LINE_READS.size(); i++) {
            spans.add(statement(LINE_READS.get(i), "select * from order_line where order_id = ?", 200 + i * 50L, 10)
                    .parent(jdbcParent)
                    .build());
        }
        spans.add(span("lines")
                .named("result-set")
                .kind(Span.Kind.CLIENT)
                .parent(jdbcParent)
                .at(215, 5)
                .tag("jdbc.row-count", "3")
                .tag("jdbc.datasource.name", "test")
                .tag("jdbc.datasource.pool", "orders-db")
                .build());
        spans.add(statement("update", "update customer_order set status = ?", 420, 5)
                .parent(jdbcParent)
                .exception("org.postgresql.util.PSQLException", "deadlock detected")
                .build());
        spans.add(span("partner")
                .named("http post")
                .kind(Span.Kind.CLIENT)
                .parent(handlerParent)
                .at(500, 300)
                .tag("http.url", "http://partner/orders")
                .build());
        spans.add(connection("connection").parent(handlerParent).build());
        return spans;
    }

    private static TraceData traceOf(SpanData root, List<SpanData> work) {
        List<SpanData> spans = new ArrayList<>(work);
        if (root != null) {
            spans.add(root);
        }
        return TraceDatas.of("trace1", spans.toArray(SpanData[]::new));
    }

    private static SpanData handler() {
        return span("handler")
                .named("http get /orders")
                .kind(Span.Kind.SERVER)
                .at(0, 1000)
                .build();
    }

    private static TraceData recorded() {
        return traceOf(handler(), orderWork("handler", "handler"));
    }

    private static TraceData fixedLibrary() {
        return traceOf(handler(), orderWork("handler", "connection"));
    }

    private static SpanNode child(SpanNode parent, String spanId) {
        return parent.children().stream()
                .filter(node -> node.spanId().equals(spanId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no child " + spanId + " under " + parent.spanId()));
    }

    private static List<String> childIds(SpanNode node) {
        return node.children().stream().map(SpanNode::spanId).toList();
    }

    private static TraceTree judged(TraceData traceData) {
        return DETECTOR.detectIssues(mapper.map(traceData, mapper.forSummary(stackTraces)));
    }

    private static TraceSummary summaryOf(TraceData traceData) {
        return SUMMARIES.of(judged(traceData), new TraceFacts(false, List.of(), List.of(), 0, 0));
    }

    private static <T extends TraceIssue> T onlyIssue(TraceSummary summary, IssueType type, Class<T> shape) {
        List<TraceIssue> issues =
                summary.issues().stream().filter(issue -> issue.type() == type).toList();
        assertThat(issues).as("%s among %s", type, summary.issues()).hasSize(1);
        return shape.cast(issues.getFirst());
    }

    @Test
    void theRecordedShapeIsServedAsTheFixedLibraryRecordsIt() {
        SpanNode served = map(mapper, recorded()).rootSpan();

        assertThat(childIds(served)).containsExactly("connection", "partner");
        assertThat(childIds(child(served, "connection")))
                .containsExactly("line-1", "lines", "line-2", "line-3", "line-4", "line-5", "update");
        assertThat(served).isEqualTo(map(mapper, fixedLibrary()).rootSpan());
    }

    /** The handler's self time already set aside what the statements beside a connection covered. */
    @Test
    void theHandlerAndTheConnectionKeepTheirSelfTimes() {
        for (TraceData traceData : List.of(recorded(), fixedLibrary())) {
            SpanNode handler = map(mapper, traceData).rootSpan();

            // 1000 less the connection's edges (10 + 20), the statements and result set (60) and the call (300)
            assertThat(handler.selfMs()).isEqualTo(610);
            // the wait for the pool and the time after the commit
            assertThat(child(handler, "connection").selfMs()).isEqualTo(30);
        }
    }

    @Test
    void theSummaryReadsTheSameOnBothShapes() {
        TraceSummary recorded = summaryOf(recorded());

        RepeatedQueryIssue repeated = onlyIssue(recorded, IssueType.REPEATED_QUERY, RepeatedQueryIssue.class);
        assertThat(repeated.spanId()).isEqualTo("handler");
        assertThat(repeated.count()).isEqualTo(5);
        assertThat(repeated.totalMs()).isEqualTo(50);
        assertThat(repeated.spanIds()).containsExactlyElementsOf(LINE_READS);
        ConnectionHeldIssue held = onlyIssue(recorded, IssueType.CONNECTION_HELD, ConnectionHeldIssue.class);
        assertThat(held.spanId()).isEqualTo("connection");
        assertThat(held.heldMs()).isEqualTo(790);
        assertThat(held.unusedMs()).isEqualTo(475);
        assertThat(held.callSpanIds()).containsExactly("partner");
        assertThat(recorded.cause().spanId()).as("the deepest failure").isEqualTo("update");
        assertThat(recorded.hotspots())
                .extracting(TraceSummary.Hotspot::spanId, TraceSummary.Hotspot::selfMs)
                .containsExactly(tuple("handler", 610L), tuple("partner", 300L), tuple("connection", 30L));
        assertThat(recorded.counts().spans()).isEqualTo(10);
        assertThat(recorded.counts().queries().count()).isEqualTo(6);
        assertThat(recorded.counts().queries().totalDurationMs()).isEqualTo(55);
        assertThat(recorded).isEqualTo(summaryOf(fixedLibrary()));
    }

    /** A request still running has not exported its handler, so the connection heads a subtree of its own. */
    @Test
    void anIncompleteTraceNestsTheStatementsUnderTheConnectionItHolds() {
        TraceTree tree = map(mapper, traceOf(null, orderWork("handler", "handler")));

        assertThat(tree.rootSpan()).isNull();
        assertThat(tree.orphans()).extracting(SpanNode::spanId).containsExactly("connection", "partner");
        assertThat(childIds(tree.orphans().getFirst()))
                .containsExactly("line-1", "lines", "line-2", "line-3", "line-4", "line-5", "update");
    }

    /**
     * A subtree's head carries the queries under it, so the connection heading one now raises the N+1 the handler
     * will raise once it arrives, as it does where the library nests them itself.
     */
    @Test
    void theConnectionHeadingAnIncompleteTraceRaisesItsRepeatedQueries() {
        TraceSummary summary = SUMMARIES.of(
                judged(traceOf(null, orderWork("handler", "handler"))),
                new TraceFacts(false, List.of(), List.of(), 0, 0));

        RepeatedQueryIssue repeated = onlyIssue(summary, IssueType.REPEATED_QUERY, RepeatedQueryIssue.class);
        assertThat(repeated.spanId()).isEqualTo("connection");
        assertThat(repeated.spanIds()).containsExactlyElementsOf(LINE_READS);
        assertThat(summary)
                .isEqualTo(SUMMARIES.of(
                        judged(traceOf(null, orderWork("handler", "connection"))),
                        new TraceFacts(false, List.of(), List.of(), 0, 0)));
    }

    @Test
    void statementsOfAnAsyncTaskNestInsideTheTask() {
        TraceData traceData = traceOf(handler(), withTask(orderWork("task", "task")));

        TraceTree whole = map(mapper, traceData);
        SpanNode task = child(whole.rootSpan(), "task");
        SpanNode connection = child(task, "connection");
        TraceTree subtree = mapSubtree(mapper, traceData, "task");

        assertThat(task.asyncEntry()).isTrue();
        assertThat(connection.asyncEntry()).isFalse();
        assertThat(connection.children()).extracting(SpanNode::asyncEntry).containsOnly(false);
        assertThat(childIds(connection)).hasSize(7);
        assertThat(subtree.rootSpan()).isEqualTo(task);
        assertThat(subtree.spanCount()).isEqualTo(10);
        assertThat(subtree.queries().count()).isEqualTo(6);
        assertThat(subtree.queries().totalDurationMs()).isEqualTo(55);
    }

    private static List<SpanData> withTask(List<SpanData> work) {
        List<SpanData> spans = new ArrayList<>(work);
        spans.add(asyncTask("task").parent("handler").at(50, 900).build());
        return spans;
    }

    /** The bundle never changes what it stored, so the spans the Queries tab reads keep their recorded parent. */
    @Test
    void theStoredSpansKeepTheirRecordedParents() {
        TraceData traceData = recorded();

        map(mapper, traceData);

        assertThat(traceData.spans().stream()
                        .filter(span -> LINE_READS.contains(span.spanId()))
                        .map(SpanData::parentId))
                .containsOnly("handler");
    }
}
