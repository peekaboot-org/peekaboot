package org.peekaboot.backend.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.SpanNodes.node;

import io.micrometer.common.KeyValue;
import io.micrometer.tracing.Span;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.observation.tracing.QueryContext;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.api.IssueSeverity;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.IssueUnit;
import org.peekaboot.backend.domain.trace.RepeatedQueryIssue;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.SqlStatement;
import org.peekaboot.backend.testsupport.SpanNodes;
import org.peekaboot.backend.tracing.query.QueryTextMaskingObservationFilter;

class RepeatedQueriesTest {

    private static SpanNode query(String spanId, String sql, long durationMs) {
        return node(spanId)
                .named("query")
                .kind(Span.Kind.CLIENT)
                .durationMs(durationMs)
                .statement(new SqlStatement(sql, null, List.of(), 0, false))
                .build();
    }

    private static SpanNodes.Builder connection(String spanId) {
        return node(spanId)
                .named("connection")
                .kind(Span.Kind.CLIENT)
                .tags(Map.of("jdbc.datasource.name", "dataSource"));
    }

    private static SpanNode resultSet(String spanId) {
        return node(spanId)
                .named("result-set")
                .kind(Span.Kind.CLIENT)
                .tags(Map.of("jdbc.row-count", "1"))
                .build();
    }

    @Test
    void flagsAStatementTheSpanRanAtTheThreshold() {
        List<SpanNode> lines = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            lines.add(query("q" + i, "select * from order_line where order_id = " + i, 2));
        }
        SpanNode parent =
                node("handler").named("OrderService.listOrders").children(lines).build();

        List<RepeatedQueryIssue> issues = RepeatedQueries.under(parent, 5);

        assertThat(issues)
                .containsExactly(new RepeatedQueryIssue(
                        IssueType.REPEATED_QUERY,
                        IssueSeverity.WARNING,
                        "handler",
                        5,
                        5,
                        IssueUnit.QUERIES,
                        "This span ran the same statement 5 times, 10 ms in total.",
                        "select * from order_line where order_id = ?",
                        5,
                        10,
                        List.of("q1", "q2", "q3", "q4", "q5")));
    }

    @Test
    void staysQuietBelowTheThreshold() {
        SpanNode parent = node("handler")
                .children(List.of(
                        query("q1", "select 1 from t where id = 1", 1), query("q2", "select 1 from t where id = 2", 1)))
                .build();

        assertThat(RepeatedQueries.under(parent, 3)).isEmpty();
    }

    /** Outside a transaction each query opens its own connection, recorded beside the query with its result set. */
    @Test
    void groupsQueriesBesideTheirConnectionSpans() {
        List<SpanNode> spans = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            spans.add(connection("c" + i).build());
            spans.add(query("q" + i, "select * from person where id = " + i, 1));
            spans.add(resultSet("r" + i));
        }
        SpanNode parent = node("handler").children(spans).build();

        assertThat(RepeatedQueries.under(parent, 5)).singleElement().satisfies(issue -> {
            assertThat(issue.statement()).isEqualTo("select * from person where id = ?");
            assertThat(issue.spanIds()).containsExactly("q1", "q2", "q3", "q4", "q5");
        });
    }

    /** datasource-micrometer with the connection as parent: a loop outside a transaction opens one connection per query. */
    @Test
    void groupsQueriesNestedUnderTheirConnectionSpans() {
        SpanNode parent = node("handler").children(personLoop(5, 0)).build();

        assertThat(RepeatedQueries.under(parent, 5)).singleElement().satisfies(issue -> {
            assertThat(issue.spanId()).isEqualTo("handler");
            assertThat(issue.statement()).isEqualTo("select * from person where id = ?");
            assertThat(issue.spanIds()).containsExactly("q1", "q2", "q3", "q4", "q5");
        });
    }

    @Test
    void groupsQueriesOfBothShapesTogether() {
        SpanNode parent = node("handler").children(personLoop(2, 3)).build();

        assertThat(RepeatedQueries.under(parent, 5))
                .singleElement()
                .satisfies(issue -> assertThat(issue.spanIds()).containsExactly("q1", "q2", "q3", "q4", "q5"));
    }

    /** Inside a transaction the queries share one connection, and the span above it ran them. */
    @Test
    void groupsTheQueriesOfOneTransactionUnderTheSpanAboveItsConnection() {
        List<SpanNode> inTransaction = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            inTransaction.add(query("q" + i, "select * from person where id = " + i, 1));
        }
        SpanNode connection = connection("c").children(inTransaction).build();

        assertThat(RepeatedQueries.under(
                        node("handler").children(List.of(connection)).build(), 5))
                .singleElement()
                .satisfies(issue -> {
                    assertThat(issue.spanId()).isEqualTo("handler");
                    assertThat(issue.spanIds()).containsExactly("q1", "q2", "q3", "q4", "q5");
                });
    }

    /** Queries nested ({@code nested}) and beside ({@code beside}) their connection spans, numbered from 1. */
    private static List<SpanNode> personLoop(int nested, int beside) {
        List<SpanNode> spans = new ArrayList<>();
        for (int i = 1; i <= nested + beside; i++) {
            SpanNode query = query("q" + i, "select * from person where id = " + i, 1);
            if (i <= nested) {
                spans.add(connection("c" + i)
                        .children(List.of(query, resultSet("r" + i)))
                        .build());
            } else {
                spans.add(connection("c" + i).build());
                spans.add(query);
                spans.add(resultSet("r" + i));
            }
        }
        return spans;
    }

    /**
     * A transaction opened inside another on the same pool leaves the statements run while both were open beside the
     * connections, so the issue lists them by start, as they were recorded, not by where the tree hangs them.
     */
    @Test
    void listsTheQueriesInTheOrderTheyStartedWhereverTheTreeHangsThem() {
        Instant t0 = Instant.parse("2026-12-27T10:00:00Z");
        List<SpanNode> lines = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            lines.add(node("q" + i)
                    .named("query")
                    .kind(Span.Kind.CLIENT)
                    .startTime(t0.plusMillis(i * 10L))
                    .durationMs(1)
                    .statement(new SqlStatement(
                            "select * from order_line where order_id = " + i, null, List.of(), 0, false))
                    .build());
        }
        SpanNode outer = connection("outer")
                .startTime(t0)
                .children(List.of(lines.get(0), lines.get(1), lines.get(4), lines.get(5)))
                .build();
        SpanNode inner = connection("inner").startTime(t0.plusMillis(25)).build();
        SpanNode parent = node("handler")
                .children(List.of(outer, inner, lines.get(2), lines.get(3)))
                .build();

        assertThat(RepeatedQueries.under(parent, 5))
                .singleElement()
                .satisfies(issue -> assertThat(issue.spanIds()).containsExactly("q1", "q2", "q3", "q4", "q5", "q6"));
    }

    /** The span that ran the queries carries the issue, so its ancestors do not repeat it. */
    @Test
    void countsOnlyTheDirectChildren() {
        List<SpanNode> lines = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            lines.add(query("q" + i, "select * from order_line where order_id = " + i, 1));
        }
        SpanNode loop = node("loop").children(lines).build();

        assertThat(RepeatedQueries.under(node("handler").children(List.of(loop)).build(), 5))
                .isEmpty();
    }

    @Test
    void groupsEachStatementOnItsOwn() {
        List<SpanNode> mixed = new ArrayList<>();
        for (int i = 1; i <= 2; i++) {
            mixed.add(query("a" + i, "select * from a where id = " + i, 1));
            mixed.add(query("b" + i, "select * from b where id = " + i, 1));
        }
        SpanNode parent = node("handler").children(mixed).build();

        assertThat(RepeatedQueries.under(parent, 2))
                .extracting(RepeatedQueryIssue::statement)
                .containsExactly("select * from a where id = ?", "select * from b where id = ?");
    }

    /** Repeated store commands are an N+1 too, so they count where their span records the command. */
    @Test
    void flagsAStoreCommandTheSpanRanAgainAndAgain() {
        List<SpanNode> commands = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            commands.add(node("r" + i)
                    .named("get")
                    .kind(Span.Kind.CLIENT)
                    .durationMs(1)
                    .tags(Map.of("db.system", "redis", "db.operation", "GET"))
                    .statement(new SqlStatement("GET customer:" + i, null, List.of(), 0, false))
                    .build());
        }

        assertThat(RepeatedQueries.under(node("handler").children(commands).build(), 3))
                .singleElement()
                .extracting(RepeatedQueryIssue::message, RepeatedQueryIssue::spanIds)
                .containsExactly("This span ran the same statement 3 times, 3 ms in total.", List.of("r1", "r2", "r3"));
    }

    /** A Redis command or a query recorded without SQL has no statement to compare. */
    @Test
    void ignoresQueriesWithoutAStatement() {
        List<SpanNode> commands = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            commands.add(node("r" + i)
                    .named("get")
                    .kind(Span.Kind.CLIENT)
                    .tags(Map.of("db.system", "redis"))
                    .build());
        }

        assertThat(RepeatedQueries.under(node("handler").children(commands).build(), 2))
                .isEmpty();
    }

    /**
     * Two different SQL Server statements read only up to their temp table, so both become {@code SELECT a FROM ?};
     * the same masked text says nothing about the statements being the same.
     */
    @Test
    void statementsMaskedToTheEndAreNeverRepeated() {
        SpanNode parent = node("handler")
                .children(List.of(
                        unparsedQuery("q1", "SELECT a FROM #orders WHERE id = 1"),
                        unparsedQuery("q2", "SELECT a FROM #customers WHERE id = 1")))
                .build();

        assertThat(parent.children())
                .extracting(child -> child.statement().text())
                .containsOnly("SELECT a FROM ?");
        assertThat(RepeatedQueries.under(parent, 2)).isEmpty();
    }

    @Test
    void searchesWithAnEscapeCharacterCount() {
        String search = "SELECT a FROM orders WHERE b LIKE 'x%' ESCAPE '\\'";
        SpanNode parent = node("handler")
                .children(List.of(unparsedQuery("q1", search), unparsedQuery("q2", search)))
                .build();

        assertThat(RepeatedQueries.under(parent, 2))
                .extracting(RepeatedQueryIssue::statement)
                .containsExactly("SELECT a FROM orders WHERE b LIKE ? ESCAPE ?");
    }

    /** The query span as Peekaboot's own filter tags a statement the OpenTelemetry convention could not parse. */
    private static SpanNode unparsedQuery(String spanId, String sql) {
        QueryContext context = new QueryContext();
        context.setUrl("jdbc:sqlserver://db.internal:1433;databaseName=orders");
        context.setQueryInfoList(List.of(new QueryInfo(sql)));
        new QueryTextMaskingObservationFilter().map(context);
        Map<String, String> tags =
                context.getAllKeyValues().stream().collect(Collectors.toMap(KeyValue::getKey, KeyValue::getValue));
        return node(spanId)
                .named("SELECT")
                .kind(Span.Kind.CLIENT)
                .durationMs(1)
                .tags(tags)
                .statement(new SqlStatement(tags.get("peekaboot.db.query.text"), null, List.of(), 0, false))
                .build();
    }
}
