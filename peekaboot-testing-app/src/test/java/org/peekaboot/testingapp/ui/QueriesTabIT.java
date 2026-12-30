package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.integration.TestSpans;
import org.peekaboot.testingapp.integration.TraceShapes;

/** The trace-detail overlay's Queries tab, and the links from its entries back to the span tree. */
class QueriesTabIT extends TraceOverlayTestBase {

    /**
     * Stores a request whose {@code @Async} task ran a query two levels under its entry span,
     * and returns the trace id. The sample app's async work runs no query, so the shape is
     * written straight to the store.
     */
    private String storeAsyncQueryTrace() {
        return stored(TraceShapes::asyncQuery);
    }

    /**
     * Each Queries-tab entry links back to its span in the Spans tab's tree - the row is
     * scrolled to, focused and temporarily highlighted. The reverse link (a query span's
     * panel jumping to its Queries-tab entry) no longer exists: the statement sits in the
     * span's own query panel now (see spans.js's module doc), so this is a one-way cross-link.
     * Also the one test that proves a real jump applies {@code pk-jump-flash} at all -
     * SpansTabIT.jumpFlashOutranksAHoveredRow adds the class by hand, so it never exercises
     * jumpToElement itself.
     */
    @Test
    void queryEntrySpanLinkJumpsBackToItsSpanRow() {
        openOverlayFromToolbar();
        overlay.openTab("queries");
        overlay.waitFor(".pk-query-item .pk-span-tree-link");
        String spanId = (String)
                overlay.evaluate("root => root.querySelector('.pk-query-item .pk-span-tree-link').dataset.spanId");

        overlay.click(".pk-query-item .pk-span-tree-link");

        overlay.waitUntil("root => root.querySelector('.pk-tab[aria-selected=\"true\"]')?.dataset.tab === 'spans'");
        assertThat(awaitJumpLanding()).containsEntry("flashed", spanId).containsEntry("focused", spanId);
    }

    /** The Queries and Logs tabs' links back to the span tree are one control: same class, same glyph, a name each. */
    @Test
    void queriesAndLogsLinkToTheSpanTreeWithTheSameControl() {
        Object queryLink = importModule("trace-detail/tabs/queries.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, {data: {queries: [{durationMs: 1, dbSystem: 'h2', spanId: 's1',
                    statement: {text: 'SELECT 1', formatted: null, parameters: []}}]}}, {goToSpan: () => {}});
                const link = container.querySelector('.pk-query-meta button');
                return [link.className, link.textContent, link.dataset.spanId, link.getAttribute('aria-label')].join('|');
            })()
            """);
        Object logLink = importModule("trace-detail/tabs/logs.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, {data: {rootSpan: {spanId: 's1', name: 'a'},
                    logs: [{spanId: 's1', level: 'INFO', message: 'x', timestamp: '2026-01-01T00:00:00Z'}]}}, {goToSpan: () => {}});
                const link = container.querySelector('.pk-log__span-row button:not(.pk-log__span)');
                return [link.className, link.textContent, link.dataset.spanId, link.getAttribute('aria-label')].join('|');
            })()
            """);

        assertThat(queryLink)
                .isEqualTo("pk-unbutton pk-icon-btn pk-span-tree-link|⤶|s1|Show this query's span in the span tree");
        assertThat(logLink).isEqualTo("pk-unbutton pk-icon-btn pk-span-tree-link|⤶|s1|Show span s1 in the span tree");
    }

    /** While the root is missing, the Logs tab still finds its spans, in the arrived subtrees. */
    @Test
    void theLogsTabFindsItsSpansInAnInFlightTrace() {
        Object spanName = importModule("trace-detail/tabs/logs.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, {data: {rootSpan: null, orphans: [{spanId: 's1', label: 'PersonService.find'}],
                    logs: [{spanId: 's1', level: 'INFO', message: 'x', timestamp: '2026-01-01T00:00:00Z'}]}}, {goToSpan: () => {}});
                return container.querySelector('.pk-log__span')?.textContent ?? null;
            })()
            """);

        assertThat(spanName).isEqualTo("PersonService.find");
    }

    /**
     * An async subtree starts collapsed, so a Queries link to a span inside one points at a
     * hidden row: the scroll and the focus do nothing there and the flash lands out of sight.
     * The jump opens the subtree first.
     */
    @Test
    void aQueryLinkRevealsItsSpanInsideACollapsedAsyncSubtree() {
        String traceId = storeAsyncQueryTrace();
        openTraceDeepLink(traceId, "/queries");
        overlay.waitFor(".pk-query-item .pk-span-tree-link[data-span-id='async-query']");

        overlay.click(".pk-query-item .pk-span-tree-link[data-span-id='async-query']");

        assertThat(awaitJumpLanding())
                .containsEntry("flashed", "async-query")
                .containsEntry("focused", "async-query")
                .containsEntry("visible", true);
        assertThat(
                        overlay.evaluate(
                                "root => root.querySelector('.pk-gantt-span--async .pk-gantt-toggle').getAttribute('aria-expanded')"))
                .isEqualTo("true");
    }

    /** The query span lands after the response, so the overlay is opened once the store serves it. */
    @Test
    void queriesTabListsTheJdbcQueryFromThePersonsPage() {
        openPersonsPage();
        awaitTrace(toolbar.traceId(), "trace => (trace.data.queries || []).length > 0");
        toolbar.openOverlay();
        overlay.openTab("queries");
        overlay.waitFor(".pk-code-block");

        String sql = overlay.text(".pk-code-block");
        assertThat(sql.toLowerCase(Locale.ROOT)).contains("select");
    }

    /**
     * The SLOW pill reads severity.js's querySeverity() - the query threshold behind the
     * backend's SLOW_QUERY issue (slowQueryThresholdMs, default 50) - not the span
     * thresholds, and not a bare literal re-derived on the same line. Imports queries.js
     * directly (SharedModuleIT's pk-blank.html pattern) rather than driving a real slow
     * query through the app, and pins the exact boundary (49ms must NOT get the label;
     * 50ms - the threshold itself, IssueDetector compares with >= - must), and that a
     * threshold one higher moves it (see severity.js's own boundary tests in SeverityModuleIT). The pill is trace-stats.js's slowBadge(), the one the Traces tab and
     * the overlay header show, beside the duration rather than in its text.
     */
    @Test
    void queriesTabSlowPillFollowsTheQueryThresholdAtTheBoundary() {
        Object labels = importModule("trace-detail/tabs/queries.js", """
            (() => {
                const queries = [
                    {durationMs: 49, dbSystem: 'h2', rowCount: 1},
                    {durationMs: 50, dbSystem: 'h2', rowCount: 1}
                ];
                const atDefault = document.createElement('div');
                m.render(atDefault, {data: {queries}}, {features: {slowQueryThresholdMs: 50}});
                const published = document.createElement('div');
                m.render(published, {data: {queries}}, {features: {slowQueryThresholdMs: 51}});
                const labelsIn = el => Array.from(el.querySelectorAll('.pk-query-meta')).map(meta =>
                    meta.querySelector('.pk-query__duration').textContent + '|'
                        + Array.from(meta.querySelectorAll('.pk-badge.pk-badge--warn'), pill => pill.textContent).join());
                return [...labelsIn(atDefault), ...labelsIn(published)];
            })()
            """);

        @SuppressWarnings("unchecked")
        List<String> durationLabels = (List<String>) labels;
        assertThat(durationLabels).containsExactly("49ms|", "50ms|SLOW", "49ms|", "50ms|");
    }

    /** The server judges only SQL slow (SLOW_QUERY), so a data store command at the same duration gets no pill. */
    @Test
    void aSlowDataStoreCommandGetsNoSlowPill() {
        String traceId = stored(traceOf -> List.of(
                TestSpans.span(traceOf, "root")
                        .named("http get")
                        .kind(Span.Kind.SERVER)
                        .at(0, 200)
                        .build(),
                command(traceOf, "redis", 1)
                        .at(1, 60)
                        .tag("db.system", "redis")
                        .tag("db.operation", "GET")
                        .build(),
                command(traceOf, "sql", 70)
                        .at(70, 60)
                        .tag("db.system", "h2")
                        .tag("db.operation", "SELECT")
                        .tag("db.statement", "SELECT 1")
                        .build()));
        String trace =
                awaitTrace(traceId, "trace => trace.data.queries.length === 2").toString();

        Object labels = importModule("trace-detail/tabs/queries.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg), {features: {slowQueryThresholdMs: 50}});
                return Array.from(container.querySelectorAll('.pk-query-meta'), meta =>
                    meta.querySelector('.pk-query__duration').textContent + '|'
                        + Array.from(meta.querySelectorAll('.pk-badge.pk-badge--warn'), pill => pill.textContent).join());
            })()
            """, trace);

        assertThat(labels).isEqualTo(List.of("60ms|", "60ms|SLOW"));
    }

    /**
     * The tab's badge is the trace's SQL query count and shows nothing at zero, so a trace of Redis
     * commands alone has no badge while the tab still lists them.
     */
    @Test
    void aTraceOfDataStoreCommandsOnlyHasNoQueriesBadgeButListsThem() {
        String traceId = stored(traceOf -> List.of(
                TestSpans.span(traceOf, "root")
                        .named("http get")
                        .kind(Span.Kind.SERVER)
                        .at(0, 20)
                        .build(),
                command(traceOf, "get", 1)
                        .tag("db.system", "redis")
                        .tag("db.operation", "GET")
                        .build(),
                command(traceOf, "set", 2)
                        .tag("db.system", "redis")
                        .tag("db.operation", "SET")
                        .build()));
        awaitTrace(traceId, "trace => trace.data.queries.length === 2");

        openTraceDeepLink(traceId, "/queries");
        overlay.waitFor(".pk-query-item");

        assertThat(overlay.text(".pk-tab[data-tab='queries']")).isEqualTo("Queries");
        assertThat(overlay.evaluate("root => root.querySelectorAll('.pk-query-item').length"))
                .isEqualTo(2);
    }

    /** The tab hands the dashboard's locale to the statement it shows. */
    @Test
    void queriesTabCountsOmittedParameterSetsInTheDashboardLocale() {
        Object note = importModule("trace-detail/tabs/queries.js", """
            (() => {
                const statement = {text: 'INSERT 1', formatted: null, parameters: [['1']], omittedParameterSets: 1234};
                const container = document.createElement('div');
                m.render(container, {data: {queries: [{durationMs: 1, dbSystem: 'h2', spanId: 's1', statement}]}},
                    {locale: 'de-DE'});
                return container.querySelector('.pk-sql__params-omitted').textContent;
            })()
            """);

        assertThat(note).isEqualTo("1.234 parameter sets omitted");
    }

    /** The label adds the DataSource name only where it says more than the system already does. */
    @Test
    void queriesTabNamesTheDataSourceBesideTheSystemOnlyWhenItAddsSomething() {
        Object labels = importModule("trace-detail/tabs/queries.js", """
            (() => {
                const statement = {text: 'SELECT 1', formatted: null, parameters: []};
                const container = document.createElement('div');
                m.render(container, {data: {queries: [
                    {statement, durationMs: 1, dbSystem: 'H2', dataSourceName: 'orders-db'},
                    {statement, durationMs: 1, dbSystem: 'MYSQL', dataSourceName: 'inventory-db'},
                    {statement, durationMs: 1, dbSystem: 'H2'},
                    {statement, durationMs: 1, dbSystem: 'inventory-db', dataSourceName: 'inventory-db'},
                    {statement, durationMs: 1, dbSystem: 'h2', dataSourceName: 'H2'}
                ]}});
                return Array.from(container.querySelectorAll('.pk-query-system')).map(label => label.textContent);
            })()
            """);

        assertThat(labels)
                .isEqualTo(
                        List.of("1. H2 · orders-db", "2. MYSQL · inventory-db", "3. H2", "4. INVENTORY-DB", "5. H2"));
    }

    /** From a second up a query's duration is a decimal figure, so it takes the dashboard's decimal mark. */
    @Test
    void queriesTabWritesAQuerysDurationInTheDashboardLocale() {
        Object duration = importModule("trace-detail/tabs/queries.js", """
            (() => {
                const statement = {text: 'SELECT 1', formatted: null, parameters: []};
                const container = document.createElement('div');
                m.render(container, {data: {queries: [{durationMs: 1500, dbSystem: 'h2', spanId: 's1', statement}]}},
                    {locale: 'de-DE'});
                return container.querySelector('.pk-query__duration').textContent;
            })()
            """);

        assertThat(duration).isEqualTo("1,50s");
    }

    /**
     * A client such as Lettuce records its command and no statement. The row names the command and
     * offers nothing that only fits SQL, and neither does a Redis statement, which Lettuce records
     * with its command arguments on. The SQL query proves the controls are there to leave out.
     */
    @Test
    void aQueryWithoutAStatementShowsItsCommand() {
        String traceId = stored(traceOf -> List.of(
                TestSpans.span(traceOf, "root")
                        .named("http get")
                        .kind(Span.Kind.SERVER)
                        .at(0, 20)
                        .build(),
                command(traceOf, "micrometer", 1)
                        .tag("db.system", "redis")
                        .tag("db.operation", "GET")
                        .build(),
                command(traceOf, "otel", 2)
                        .tag("db.system.name", "redis")
                        .tag("db.operation.name", "SET")
                        .build(),
                command(traceOf, "unnamed", 3).tag("db.system", "redis").build(),
                command(traceOf, "sql", 4)
                        .tag("db.system", "h2")
                        .tag("db.operation", "SELECT")
                        .tag("db.statement", "SELECT 1")
                        .build(),
                command(traceOf, "arguments", 5)
                        .tag("db.system", "redis")
                        .tag("db.operation", "GET")
                        .tag("db.statement", "GET key<k>")
                        .build()));
        String trace =
                awaitTrace(traceId, "trace => trace.data.queries.length === 5").toString();

        Object rows = importModule("trace-detail/tabs/queries.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg), {sqlStudioLink: () => document.createElement('a')});
                return Array.from(container.querySelectorAll('.pk-query-item')).map(row =>
                    row.querySelector('.pk-query-system').textContent
                        + '|' + row.querySelector('.pk-code-block').textContent
                        + '|' + row.querySelectorAll('button, a').length);
            })()
            """, trace);

        assertThat(rows)
                .isEqualTo(List.of(
                        "1. REDIS|GET|0",
                        "2. REDIS|SET|0",
                        "3. REDIS|Unknown query|0",
                        "4. H2|SELECT 1|3",
                        "5. REDIS|GET key<k>|0"));
    }

    /** A statement of a store other than Redis has no SQL to copy and no data source for Studio to run it on. */
    @Test
    void aMongoDbStatementOffersNoSqlControls() {
        String traceId = stored(traceOf -> List.of(
                TestSpans.span(traceOf, "root")
                        .named("http get")
                        .kind(Span.Kind.SERVER)
                        .at(0, 20)
                        .build(),
                command(traceOf, "mongo", 1)
                        .tag("db.system.name", "mongodb")
                        .tag("db.operation.name", "find")
                        .tag("db.query.text", "{\"find\": \"person\"}")
                        .build(),
                command(traceOf, "sql", 2)
                        .tag("db.system", "h2")
                        .tag("db.operation", "SELECT")
                        .tag("db.statement", "SELECT 1")
                        .build()));
        String trace =
                awaitTrace(traceId, "trace => trace.data.queries.length === 2").toString();

        Object rows = importModule("trace-detail/tabs/queries.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg), {sqlStudioLink: () => document.createElement('a')});
                return Array.from(container.querySelectorAll('.pk-query-item')).map(row =>
                    row.querySelector('.pk-code-block').textContent
                        + '|' + row.querySelectorAll('button, a').length);
            })()
            """, trace);

        assertThat(rows).isEqualTo(List.of("{\"find\": \"person\"}|0", "SELECT 1|3"));
    }

    private static TestSpans.SpanBuilder command(String traceId, String spanId, long startMs) {
        return TestSpans.span(traceId, spanId)
                .parent("root")
                .kind(Span.Kind.CLIENT)
                .at(startMs, 1);
    }
}
