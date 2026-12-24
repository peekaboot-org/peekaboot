package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.testingapp.integration.TraceShapes;

/**
 * Where a tab of the trace overlay stands when the reader opens it or comes back to it. All four
 * tabs share one scrolling element, so a tab shows where the one before it stood unless it is told.
 */
class TraceTabPositionIT extends TraceOverlayTestBase {

    /** Enough queries for the Spans and the Queries tab to be several screens long. */
    private static final int QUERIES = 80;

    /** The query that took the longest, so the Spans tab lists it above the tree. */
    private static final int HOTSPOT = 60;

    private String storeLongTrace() {
        String traceId = stored(TraceTabPositionIT::manyQueries);
        for (int i = 0; i < QUERIES; i++) {
            traceStore.addLog(new LogCapturedEvent(
                    traceId,
                    "query-" + i,
                    Instant.EPOCH.plusMillis(i),
                    i % 2 == 0 ? "WARN" : "INFO",
                    "org.peekaboot.Fixture",
                    "main",
                    "line " + i,
                    null));
        }
        return traceId;
    }

    private static List<SpanData> manyQueries(String traceId) {
        List<SpanData> spans = new ArrayList<>();
        spans.add(TraceShapes.httpRoot(traceId, "/orders").at(0, 200).build());
        for (int i = 0; i < QUERIES; i++) {
            spans.add(TraceShapes.query(traceId, "query-" + i, "root", "h2", "select " + i)
                    .named("SELECT " + i)
                    .at(i, i == HOTSPOT ? 50 : 1)
                    .build());
        }
        return spans;
    }

    /** Opens the trace in the dashboard, or on another page the way the toolbar does. */
    private void open(String traceId, String surface) {
        if ("dashboard".equals(surface)) {
            openTraceDeepLink(traceId);
        } else {
            importModule(
                    "trace-detail/trace-detail.js",
                    "m.openTraceDetail(arg[0], {basePath: arg[1]})",
                    List.of(traceId, contextPath() + "/peekaboot"));
        }
        overlay.waitFor("#pk-gantt-rows");
    }

    private void scrollTo(int top) {
        overlay.evaluate("(root, top) => { root.querySelector('#pk-tab-content').scrollTop = top; }", top);
        assertThat(scrollTop()).as("the tab is long enough to scroll there").isEqualTo(top);
    }

    private int scrollTop() {
        return ((Number) overlay.evaluate("root => root.querySelector('#pk-tab-content').scrollTop")).intValue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"dashboard", "application page"})
    void aTabOpensAtItsTopAndIsFoundWhereItWasLeft(String surface) {
        open(storeLongTrace(), surface);
        overlay.click(".pk-gantt-row[data-span-id='query-3'] .pk-span-query-toggle");
        scrollTo(900);

        overlay.openTab("queries");
        assertThat(scrollTop()).as("Queries, opened for the first time").isZero();
        scrollTo(400);

        overlay.openTab("spans");
        assertThat(scrollTop()).as("back in Spans").isEqualTo(900);
        assertThat((Boolean) overlay.evaluate("root => root.querySelector('#pk-span-query-query-3').checkVisibility()"))
                .as("the panel above the reader is still open, or the rows below it would have moved")
                .isTrue();

        overlay.openTab("queries");
        assertThat(scrollTop()).as("back in Queries").isEqualTo(400);
    }

    /** A tab switch drops the Logs tab's filters, so the list the reader comes back to is another one. */
    @Test
    void aFilteredLogsTabComesBackUnfilteredAtItsTop() {
        String traceId = storeLongTrace();
        openTraceDeepLink(traceId, "/logs?level=WARN");
        overlay.waitFor(".pk-log");
        scrollTo(300);

        overlay.openTab("spans");
        overlay.openTab("logs");

        assertThat(overlay.evaluate("root => root.querySelectorAll('.pk-log:not(.pk-log--hidden)').length"))
                .isEqualTo(QUERIES);
        assertThat(overlay.evaluate("root => root.querySelector('#pk-log-level').value"))
                .isEqualTo("");
        assertThat(scrollTop()).isZero();
        assertThat(page.url()).endsWith("#traces/" + traceId + "/logs");
    }

    @ParameterizedTest
    @ValueSource(strings = {"dashboard", "application page"})
    void aJumpToASpanLandsOnItWhereverTheSpansTabWasLeft(String surface) {
        open(storeLongTrace(), surface);
        scrollTo(300);
        overlay.openTab("queries");

        overlay.click(".pk-query-item[data-span-id='query-70'] .pk-span-tree-link");

        assertThat(awaitJumpLanding()).containsEntry("flashed", "query-70").containsEntry("focused", "query-70");
        assertThat(offsetFromTheMiddle("query-70")).isLessThan(40);
    }

    /** The jump keeps the tab's nodes, so the panel the reader opened is still there. */
    @Test
    void aJumpWithinTheSpansTabLandsOnItsSpanAndKeepsTheOpenPanels() {
        open(storeLongTrace(), "dashboard");
        overlay.click(".pk-gantt-row[data-span-id='query-3'] .pk-span-query-toggle");

        String hotspot = "query-" + HOTSPOT;
        overlay.click(".pk-gantt-hotspot[data-span-id='" + hotspot + "']");

        assertThat(awaitJumpLanding()).containsEntry("flashed", hotspot).containsEntry("focused", hotspot);
        assertThat(offsetFromTheMiddle(hotspot)).isLessThan(40);
        assertThat((Boolean) overlay.evaluate("root => root.querySelector('#pk-span-query-query-3').checkVisibility()"))
                .isTrue();
    }

    /** A second jump to a row still highlighted starts the two seconds again. */
    @Test
    void aSecondJumpToARowKeepsItsHighlightForTheWholeTime() {
        openBlankFixture();
        page.clock().install();
        page.clock().pauseAt(System.currentTimeMillis() + 60_000);
        importModuleIntoOpenPage("shared/jump.js", """
            (() => {
                const row = document.createElement('div');
                row.id = 'row';
                document.body.append(row);
                window.jump = () => m.jumpTo(row);
                window.jump();
            })()
            """, null);

        page.clock().runFor(1500);
        page.evaluate("() => window.jump()");
        page.clock().runFor(1000);
        assertThat(page.getAttribute("#row", "class")).isEqualTo("pk-jump-flash");

        page.clock().runFor(1000);
        assertThat(page.getAttribute("#row", "class")).isEmpty();
    }

    @Test
    void aTabReachedByArrowKeyKeepsThePositionsToo() {
        open(storeLongTrace(), "dashboard");
        scrollTo(900);
        overlay.evaluate("root => root.querySelector('.pk-tab[data-tab=\"spans\"]').focus()");

        page.keyboard().press("ArrowRight");
        assertThat(overlay.selectedTab()).isEqualTo("queries");
        assertThat(scrollTop()).isZero();

        page.keyboard().press("ArrowLeft");
        assertThat(overlay.selectedTab()).isEqualTo("spans");
        assertThat(scrollTop()).isEqualTo(900);
    }

    /** The positions belong to one opened trace, so the next one starts every tab at its top. */
    @Test
    void theNextTraceOpensEveryTabAtItsTop() {
        open(storeLongTrace(), "dashboard");
        scrollTo(900);
        overlay.openTab("queries");
        scrollTo(400);
        String next = storeLongTrace();

        page.evaluate("id => { location.hash = '#traces/' + id; }", next);
        overlay.awaitTrace(next);
        overlay.waitFor("#pk-gantt-rows");

        assertThat(scrollTop()).as("Spans").isZero();
        overlay.openTab("queries");
        assertThat(scrollTop()).as("Queries").isZero();
    }

    @Test
    void aSpanLinkLandsOnItsSpanAndTheTabIsFoundThereAgain() {
        openTraceDeepLink(storeLongTrace(), "/spans?span=query-40");
        assertThat(awaitJumpLanding()).containsEntry("flashed", "query-40");
        assertThat(offsetFromTheMiddle("query-40")).isLessThan(40);
        int landed = scrollTop();

        overlay.openTab("queries");
        assertThat(scrollTop()).isZero();
        overlay.openTab("spans");

        assertThat(scrollTop()).isEqualTo(landed);
    }

    @Test
    void aRefreshOfTheDashboardLeavesTheTabWhereItIs() {
        openTraceDeepLink(storeLongTrace());
        overlay.waitFor("#pk-gantt-rows");
        overlay.openTab("queries");
        scrollTo(500);
        // The refresh supersedes a first load still under way, whose answer then never ends.
        page.waitForFunction("() => document.getElementById('last-updated').textContent.startsWith('Updated')");

        refreshLeavingFocusInPlace("**/peekaboot/api/actuator/all/insights**");

        assertThat(scrollTop()).isEqualTo(500);
        assertThat(overlay.selectedTab()).isEqualTo("queries");
    }

    /** How far the middle of a span's row is from the middle of the scrolling element, in pixels. */
    private double offsetFromTheMiddle(String spanId) {
        @SuppressWarnings("unchecked")
        Map<String, Number> middles = (Map<String, Number>) overlay.evaluate("""
                (root, id) => {
                    const middle = element => {
                        const box = element.getBoundingClientRect();
                        return box.top + box.height / 2;
                    };
                    return {
                        row: middle(root.querySelector(`.pk-gantt-row[data-span-id="${id}"]`)),
                        content: middle(root.querySelector('#pk-tab-content'))
                    };
                }
                """, spanId);
        return Math.abs(
                middles.get("row").doubleValue() - middles.get("content").doubleValue());
    }
}
