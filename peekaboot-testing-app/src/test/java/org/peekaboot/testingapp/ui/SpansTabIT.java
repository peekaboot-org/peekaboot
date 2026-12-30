package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.testingapp.ui.TracePayloads.log;
import static org.peekaboot.testingapp.ui.TracePayloads.span;
import static org.peekaboot.testingapp.ui.TracePayloads.trace;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.ColorScheme;
import io.micrometer.tracing.Span;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.api.IssueSeverity;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.domain.trace.ConnectionHeldIssue;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.IssueUnit;
import org.peekaboot.backend.domain.trace.RepeatedQueryIssue;
import org.peekaboot.backend.domain.trace.SpanExceptionInfo;
import org.peekaboot.backend.domain.trace.SpanIssue;
import org.peekaboot.backend.domain.trace.SpanStatus;
import org.peekaboot.backend.domain.trace.SqlStatement;
import org.peekaboot.backend.domain.trace.TraceIssue;
import org.peekaboot.backend.domain.trace.TraceSummary;
import org.peekaboot.backend.domain.trace.call.Attributed;
import org.peekaboot.backend.domain.trace.call.DataStoreTarget;
import org.peekaboot.backend.domain.trace.call.HttpTarget;
import org.peekaboot.backend.domain.trace.call.SqlTarget;
import org.peekaboot.backend.stacktrace.StackTraceFolding.Range;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.event.SpanDataEvent;
import org.peekaboot.backend.tracing.store.CaptureEventPublisher;
import org.peekaboot.testingapp.integration.TestSpans;
import org.peekaboot.testingapp.integration.TraceShapes;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The trace-detail overlay's Spans tab: the gantt, a span's panels and its async subtrees, on real
 * captured traces, on traces written straight to the store, and on spans.js rendered directly.
 */
class SpansTabIT extends TraceOverlayTestBase {

    @Autowired
    private CaptureEventPublisher capture;

    /**
     * Stores the shape /orders produces - a query span five levels down, under a nested HTTP
     * call - with the result-set span and the log that give its row both chips, and returns
     * the trace id.
     */
    private String storeDeepQueryTrace() {
        String traceId = stored(TraceShapes::deepQuery);
        traceStore.addLog(new LogCapturedEvent(
                traceId,
                "query",
                Instant.EPOCH.plusMillis(6),
                "INFO",
                "org.peekaboot.testingapp.order.OrderService",
                "main",
                "found 8 orders",
                null));
        return traceId;
    }

    /** The span rows the Spans tab's gantt shows: rendered, and not hidden by a collapsed parent. */
    private int visibleGanttRows() {
        return ((Number) overlay.evaluate("root => [...root.querySelectorAll('#pk-gantt-rows .pk-gantt-span')]"
                        + ".filter(entry => entry.style.display !== 'none').length"))
                .intValue();
    }

    /** Every span row the Spans tab's gantt has rendered, shown or hidden; a scoped tab renders only its subtree. */
    private int renderedGanttRows() {
        return ((Number) overlay.evaluate("root => root.querySelectorAll('#pk-gantt-rows .pk-gantt-row').length"))
                .intValue();
    }

    /** A statement without parameters that no formatter laid out. */
    private static SqlStatement statement(String text) {
        return new SqlStatement(text, null, List.of(), 0, false);
    }

    private static TraceIssue issue(IssueType type, IssueSeverity severity, IssueUnit unit, String message) {
        return new SpanIssue(type, severity, "a", 0, 0, unit, message);
    }

    private static TraceIssue repeatedQuery(String message) {
        return new RepeatedQueryIssue(
                IssueType.REPEATED_QUERY,
                IssueSeverity.WARNING,
                "a",
                0,
                0,
                IssueUnit.QUERIES,
                message,
                "select 1",
                0,
                0,
                List.of());
    }

    /**
     * A 1000ms trace that dispatched an async task 100ms in. The entry span lasts 50ms, its
     * child runs from 120ms to 320ms, and a synchronous sibling sits beside the entry.
     */
    private static String asyncSubtreeTrace() {
        return trace(span("root")
                        .children(
                                span("a")
                                        .name("async task")
                                        .asyncEntry()
                                        .startTime(Instant.EPOCH.plusMillis(100))
                                        .durationMs(50)
                                        .children(span("g")
                                                .startTime(Instant.EPOCH.plusMillis(120))
                                                .durationMs(200)),
                                span("s")))
                .durationMs(1000)
                .json();
    }

    /**
     * Like {@link #asyncSubtreeTrace()} but dispatched at 900ms, so the entry's child, running
     * from 920ms to 1220ms, outlives the trace's 1000ms window. The subtree's own window is
     * 900ms to 1220ms.
     */
    private static String overflowingAsyncSubtreeTrace() {
        return trace(span("root")
                        .children(span("a")
                                .name("async task")
                                .asyncEntry()
                                .startTime(Instant.EPOCH.plusMillis(900))
                                .durationMs(50)
                                .children(span("g")
                                        .startTime(Instant.EPOCH.plusMillis(920))
                                        .durationMs(300))))
                .durationMs(1000)
                .json();
    }

    /** Whether `panelSelector` (one of a span's three `.pk-span-panel` ids) is currently the open one. */
    private boolean panelOpen(String panelSelector) {
        return (Boolean) overlay.evaluate(
                "(root, sel) => { const el = root.querySelector(sel); return el != null && getComputedStyle(el).display !== 'none'; }",
                panelSelector);
    }

    /**
     * A full-length span id on every row would crowd the tree, so a row carries none. The id
     * sits in the span's attributes panel instead, for the reader who opened the panel for
     * this span's particulars; CopyableIdIT covers the copy itself.
     */
    @Test
    void aSpanIdIsCopyableFromItsAttributesPanelNotItsRow() {
        openOverlayFromToolbar();

        assertThat((Boolean) overlay.evaluate("root => !!root.querySelector('#pk-gantt-rows .pk-gantt-row .pk-copy')"))
                .as("no row carries a copy control")
                .isFalse();
        overlay.click(".pk-gantt-all-details");
        assertThat(overlay.evaluate("root => [...root.querySelectorAll('#pk-gantt-rows .pk-gantt-span')]"
                        + ".every(entry => entry.querySelector('.pk-span-panel--attrs .pk-copy')?.dataset.pkCopy"
                        + " === entry.querySelector('.pk-gantt-row').dataset.spanId)"))
                .as("every attributes panel offers its own span's id")
                .isEqualTo(true);
    }

    /** A trace whose root has not arrived draws each arrived subtree from the left edge, in the order the backend sent them. */
    @Test
    void anInFlightTraceDrawsEachArrivedSubtreeAtTheTop() {
        String inFlight =
                trace(null).orphans(span("a"), span("b").children(span("c"))).json();

        Object rows = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                return Array.from(container.querySelectorAll('.pk-gantt-span'))
                    .map(entry => entry.querySelector('.pk-gantt-row').dataset.spanId + ':' + entry.dataset.depth);
            })()
            """, inFlight);

        assertThat(rows).isEqualTo(List.of("a:0", "b:0", "c:1"));
    }

    /**
     * One switch opens every span's details panel, and closes them all again. Its label names
     * what the next click does, worked out from the panels themselves, so it stays true after
     * the reader opens or closes panels by hand.
     */
    @Test
    void theAllDetailsSwitchOpensAndClosesEveryPanel() {
        String parentAndChild = trace(span("a").children(span("b"))).json();

        Object states = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const all = container.querySelector('.pk-gantt-all-details');
                const names = container.querySelectorAll('.pk-gantt-name__toggle');
                const snapshot = () => [all.textContent,
                    container.querySelectorAll('.pk-gantt-span--open').length,
                    container.querySelectorAll('.pk-gantt-name__toggle[aria-expanded="true"]').length].join(':');
                const states = [snapshot()];
                all.click();
                states.push(snapshot());
                names[0].click();
                states.push(snapshot());
                all.click();
                states.push(snapshot());
                all.click();
                states.push(snapshot());
                names[0].click();
                names[1].click();
                states.push(snapshot());
                return states;
            })()
            """, parentAndChild);

        @SuppressWarnings("unchecked")
        List<String> allDetailsStates = (List<String>) states;
        assertThat(allDetailsStates)
                .containsExactly(
                        "Show all details:0:0",
                        "Hide all details:2:2",
                        "Show all details:1:1",
                        "Hide all details:2:2",
                        "Show all details:0:0",
                        "Hide all details:2:2");
    }

    /**
     * A span's panels are built the first time each opens, not up front with every row, and slot
     * in by their toggle's place in the row, so their order holds whatever order they open in.
     * The all-details switch builds whatever is still missing.
     */
    @Test
    void aSpansPanelsAreBuiltWhenFirstOpenedInRowOrder() {
        String queryWithALog = trace(span("a").tag("db.system.name", "h2").statement(statement("select 1")))
                .logs(log("a", "from a"))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const entry = container.querySelector('.pk-gantt-span');
                const panels = () => [...entry.querySelectorAll('.pk-span-panel')].map(panel => panel.id).join(',');
                const before = panels();
                entry.querySelector('.pk-span-logs-toggle').click();
                const logsOpened = [panels(), entry.querySelector('#pk-span-logs-a .pk-log__message')?.textContent ?? null];
                entry.querySelector('.pk-gantt-name__toggle').click();
                const attrsOpened = [panels(), entry.querySelector('#pk-span-attrs-a .pk-span-tags__key')?.textContent ?? null];
                container.querySelector('.pk-gantt-all-details').click();
                return [before, ...logsOpened, ...attrsOpened, panels()];
            })()
            """, queryWithALog);

        assertThat(facts)
                .isEqualTo(List.of(
                        "",
                        "pk-span-logs-a",
                        "from a",
                        "pk-span-attrs-a,pk-span-logs-a",
                        "db.system.name",
                        "pk-span-attrs-a,pk-span-query-a,pk-span-logs-a"));
    }

    /**
     * The Spans tab's per-span "N logs" toggle opens that span's own logs in a panel under
     * its row, in place - no tab switch, no URL change - rather than handing off to the Logs
     * tab's own span filter the way it used to (spanLogsToggleOpensTheLogsTabFilteredToThat
     * SpanAndTheFilterIsClearable, before this became an inline panel; the Logs tab's own
     * span-name button still does that hand-off, unchanged - see LogsTabIT.logRowSpanLinkJumpsToTheSpanTree).
     *
     * <p>Runs against a real captured trace with nothing stubbed. The index page's error
     * path writes its ERROR log inside the request handler's span while
     * PersonQueryService.findAll() writes an INFO line inside its own observed span, so
     * the trace's logs genuinely sit on two different spans - proof the panel lists exactly
     * the clicked span's own logs, not every log in the trace.
     */
    @Test
    void spanLogsToggleOpensThatSpansOwnLogsInPlace() {
        openOverlayForTheMultiSpanLogTrace();

        @SuppressWarnings("unchecked")
        List<String> spansOfferingLogs = (List<String>) page.evalOnSelectorAll(
                ".pk-span-logs-toggle", "els => els.map(el => el.closest('.pk-gantt-row').dataset.spanId)");
        assertThat(spansOfferingLogs)
                .as("the Spans tab must offer a logs toggle per logging span - the helper already "
                        + "waited for the backend to serve more than one, so a shortfall here is the "
                        + "tree failing to render them, not ingestion still catching up")
                .hasSizeGreaterThan(1);
        String spanId = spansOfferingLogs.getFirst();
        String panel = "[id='pk-span-logs-" + spanId + "']";
        String toggle = ".pk-gantt-row[data-span-id='" + spanId + "'] .pk-span-logs-toggle";

        assertThat(panelOpen(panel)).as("closed until asked for").isFalse();

        overlay.click(toggle);

        assertThat(panelOpen(panel)).isTrue();
        assertThat(overlay.evaluate("root => root.querySelector('.pk-tab[aria-selected=\"true\"]').dataset.tab"))
                .as("no tab switch - the panel opened in place")
                .isEqualTo("spans");
        assertThat(page.url()).as("no URL change either").doesNotContain("span=");
        @SuppressWarnings("unchecked")
        List<String> listedSpanIds = (List<String>) overlay.evaluate(
                "(root, sel) => [...root.querySelectorAll(sel + ' .pk-log')].map(el => el.dataset.spanId)", panel);
        assertThat(listedSpanIds).as("only that span's own logs are listed").containsOnly(spanId);

        overlay.click(toggle);

        assertThat(panelOpen(panel)).isFalse();
    }

    /**
     * A span's logs panel lists that span's logs the way the Logs tab does, stack trace
     * folded included. The span tree's own log copies carry no trace, so the panel reads the
     * flat list; the trace's logs sit on more than one span, so a panel that listed them all,
     * or listed the span tree's copies, fails here. The filter-to-span chip is left out: every
     * entry already belongs to the span.
     */
    @Test
    void anOpenSpanListsExactlyItsOwnLogsWithTheirFoldedTraces() {
        String traceId = openOverlayForTheMultiSpanLogTrace();
        JsonNode logs = awaitTrace(traceId, ROOT_SPAN_EXPORTED).path("data").path("logs");
        JsonNode errorLog = logs.valueStream()
                .filter(log -> !log.path("stackTrace").isNull())
                .findFirst()
                .orElseThrow(() -> new AssertionError("no captured log carried a stack trace"));
        String spanId = errorLog.path("spanId").asString();
        List<String> ownMessages = logs.valueStream()
                .filter(log -> spanId.equals(log.path("spanId").asString()))
                .map(log -> log.path("message").asString())
                .toList();
        assertThat(logs.valueStream().map(log -> log.path("spanId").asString()))
                .as("the trace's logs sit on another span too, or listing them all would pass")
                .anyMatch(other -> !spanId.equals(other));
        String panel = "[id='pk-span-logs-" + spanId + "']";

        overlay.click(".pk-gantt-row[data-span-id='" + spanId + "'] .pk-span-logs-toggle");

        assertThat(panelOpen(panel)).isTrue();
        @SuppressWarnings("unchecked")
        List<String> listedMessages = (List<String>) overlay.evaluate(
                "(root, panel) => [...root.querySelectorAll(panel + ' .pk-log .pk-log__message')].map(el => el.textContent)",
                panel);
        assertThat(listedMessages).containsExactlyElementsOf(ownMessages);
        assertThat(overlay.evaluate("(root, panel) => root.querySelectorAll(panel + ' .pk-log__span').length", panel))
                .as("no filter-to-span chip in the span's own panel")
                .isEqualTo(0);
        @SuppressWarnings("unchecked")
        List<String> renderedFrames = (List<String>) overlay.evaluate(
                "(root, panel) => [...root.querySelectorAll(panel + ' .pk-stack-trace-block .pk-stack-trace__frame')].map(el => el.textContent)",
                panel);
        assertThat(renderedFrames)
                .containsExactlyElementsOf(
                        List.of(errorLog.path("stackTrace").asString().split("\n", -1)));

        String hiddenRuns = panel + " .pk-stack-trace-block details.pk-stack-trace__hidden";
        assertThat(page.locator(hiddenRuns).count()).isGreaterThan(0);
        assertThat(page.locator(hiddenRuns + "[open]").count()).isEqualTo(0);

        page.click(panel + " .pk-stack-trace-reveal");

        assertThat(page.locator(hiddenRuns + "[open]").count())
                .isEqualTo(page.locator(hiddenRuns).count());
        assertThat(page.getAttribute(panel + " .pk-stack-trace-reveal", "aria-pressed"))
                .isEqualTo("true");
    }

    /** A span that wrote no log gets neither a logs panel nor a toggle to open one. */
    @Test
    void aSpanWithoutLogsHasNoLogsSection() {
        String parentWithALog =
                trace(span("a").children(span("b"))).logs(log("a", "from a")).json();

        Object sections = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                container.querySelector('.pk-gantt-all-details').click();
                const row = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`);
                const panel = id => container.querySelector(`#pk-span-logs-${id}`);
                return ['a', 'b'].map(id => [
                    panel(id)?.querySelectorAll('.pk-log').length ?? 0,
                    row(id).querySelectorAll('.pk-span-logs-toggle').length].join(':'));
            })()
            """, parentWithALog);

        assertThat(sections).isEqualTo(List.of("1:1", "0:0"));
    }

    /**
     * A row's logs toggle counts the span's entries in the trace's flat log list, the one its
     * panel renders. The span tree carries no per-span copy, so a toggle counting one would
     * never appear.
     */
    @Test
    void aSpansLogsToggleCountsItsEntriesInTheTracesLogList() {
        String twoLogs =
                trace(span("a")).logs(log("a", "first"), log("a", "second")).json();

        Object label = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                return container.querySelector('.pk-span-logs-toggle')?.textContent ?? null;
            })()
            """, twoLogs);

        assertThat(label).isEqualTo("2 logs");
    }

    /**
     * A jump target a reader's pointer happens to rest on must still show the flash tint:
     * .pk-jump-flash alone (0,1,0) loses to .pk-gantt-row:hover (0,2,0) by specificity, so an
     * unguarded flash would show the hover tint instead of the highlight the jump exists to
     * draw the eye to. components.css repeats the class to outrank the hover rule, which
     * trace-detail.css declares later and which would win a tie.
     *
     * <p>The class is added by hand rather than through a real jump, so nothing here races
     * JUMP_FLASH_MS's 2s removal timer - QueriesTabIT.queryEntrySpanLinkJumpsBackToItsSpanRow
     * already covers that a real jump applies the class. Hovering and reading both the
     * hover state and the resolved background happen in one evaluate call, so there is no
     * round trip in which anything could change the row between the two reads.
     */
    @Test
    void jumpFlashOutranksAHoveredRow() {
        openOverlayFromToolbar();
        overlay.waitFor(".pk-gantt-row");
        // A specific row, by its own span id, so the row hover lands on and the row the
        // class is added to are provably the same element rather than each independently
        // resolving ".pk-gantt-row" to whichever row happens to be first.
        String spanId = (String) overlay.evaluate("root => root.querySelector('.pk-gantt-row').dataset.spanId");
        String rowSelector = ".pk-gantt-row[data-span-id='" + spanId + "']";

        page.hover(rowSelector);
        @SuppressWarnings("unchecked")
        Map<String, Object> state = (Map<String, Object>) overlay.evaluate("""
                (root, sel) => {
                    const row = root.querySelector(sel);
                    row.classList.add('pk-jump-flash');
                    return {hovered: row.matches(':hover'), background: getComputedStyle(row).backgroundColor};
                }
                """, rowSelector);

        assertThat((Boolean) state.get("hovered"))
                .as("hover must have landed on the row")
                .isTrue();
        assertThat(state.get("background")).isEqualTo(resolvedVar(TraceOverlay.HOST, "--pk-primary-light"));
    }

    /**
     * Every collapsed span above a row opens, not just the nearest: here the reader collapsed
     * both the root and the row's parent. A span the path does not pass through keeps its
     * own subtree collapsed.
     */
    @Test
    void revealingARowExpandsEveryCollapsedSpanAboveIt() {
        String twoBranches = trace(span("root")
                        .children(
                                span("mid").children(span("leaf")),
                                span("sibling").children(span("cousin"))))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const entry = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`).closest('.pk-gantt-span');
                const toggle = id => entry(id).querySelector('.pk-gantt-toggle');
                toggle('mid').click();
                toggle('sibling').click();
                toggle('root').click();
                m.revealRow(container.querySelector('.pk-gantt-row[data-span-id="leaf"]'));
                return ['mid', 'leaf', 'sibling', 'cousin'].map(id => entry(id).style.display === 'none' ? 'hidden' : 'shown')
                    .concat(['root', 'mid', 'sibling'].map(id => toggle(id).getAttribute('aria-expanded')));
            })()
            """, twoBranches);

        assertThat(facts).isEqualTo(List.of("shown", "shown", "shown", "hidden", "true", "true", "false"));
    }

    /**
     * Each span's duration cell shows the duration the way every other surface formats
     * one (formatDurationMs: "250ms", "1.50s") plus its share of the whole trace's
     * duration, and a parent's cell adds its self time. The gantt header's tick marks line
     * up with the row tracks below them. Both track and header timeline carry the same side
     * margin, so the 0%/100% ticks sit right above the start/end of the bars they describe
     * rather than further out.
     *
     * <p>The leftmost tick is the axis origin, the trace's own start: it reads "0ms"
     * rather than the "&lt;1ms" formatDurationMs() gives any sub-millisecond duration,
     * because no duration is being measured there at all.
     */
    @Test
    void spansTabShowsPercentOfTotalTraceTimeNextToEachDuration() {
        openOverlayFromToolbar();

        Object allDurationsMatchPattern = overlay.evaluate(
                "root => Array.from(root.querySelectorAll('.pk-gantt-duration'))"
                        + ".every(el => /^(<1ms|\\d+ms|\\d+\\.\\d{2}[sm]) \\u00B7 \\d{1,3}%( \\u00B7 self (<1ms|\\d+ms|\\d+\\.\\d{2}[sm]))?$/.test(el.textContent.trim()))");
        assertThat((Boolean) allDurationsMatchPattern)
                .as("every duration cell reads '<duration> · <pct>%', a parent's adds '· self <duration>'")
                .isTrue();

        String originTick =
                (String) overlay.evaluate("root => root.querySelector('.pk-gantt-header__timeline span').textContent");
        assertThat(originTick)
                .as("the axis origin is the trace's start, not a sub-millisecond measurement")
                .isEqualTo("0ms");

        BoundingBox headerBox =
                page.locator(TraceOverlay.HOST + " .pk-gantt-header__timeline").boundingBox();
        BoundingBox trackBox = page.locator(TraceOverlay.HOST + " .pk-gantt-row")
                .first()
                .locator(".pk-gantt-track")
                .boundingBox();

        assertThat(headerBox.x)
                .as("header timeline's left edge lines up with the first row's track")
                .isCloseTo(trackBox.x, Offset.offset(1.0));
        assertThat(headerBox.x + headerBox.width)
                .as("header timeline's right edge lines up with the first row's track")
                .isCloseTo(trackBox.x + trackBox.width, Offset.offset(1.0));
    }

    /**
     * .pk-btn sets every other text property but not font-family, so without one the
     * "Show all details" switch renders in the UA's button font instead of the UI's -
     * mismatched against its own toolbar's legend right beside it.
     */
    @Test
    void ganttToolbarButtonsShareTheLegendsFont() {
        openOverlayFromToolbar();
        overlay.waitFor(".pk-gantt-all-details");

        String buttonFont = (String)
                overlay.evaluate("root => getComputedStyle(root.querySelector('.pk-gantt-all-details')).fontFamily");
        String legendFont = (String)
                overlay.evaluate("root => getComputedStyle(root.querySelector('.pk-gantt-legend')).fontFamily");

        assertThat(buttonFont).isEqualTo(legendFont);
    }

    /**
     * A CSP that omits style-src 'unsafe-inline' drops every style attribute written
     * through innerHTML, but not CSSOM writes (element.style). The gantt has to survive
     * that policy: its bar positions, row indents and indent guides are the whole chart,
     * and it sets them through the CSSOM for exactly this reason. The policy is applied
     * by adding the header to the real dashboard response (its body is untouched), so the dashboard
     * document and the overlay it opens are what runs under it - the toolbar's own page
     * is served before the route is installed and is not covered here.
     *
     * <p>Two positive controls keep the test from passing with no policy in force at all:
     * the header is asserted on the navigation response, and a probe element whose style
     * arrives as a parsed attribute is asserted not to take the width it asks for. The
     * probe runs last, since the violation it provokes is the one console message this
     * test does expect.
     */
    @Test
    void ganttSurvivesAHostPageWhoseCspForbidsInlineStyles() {
        List<String> cspViolations = new ArrayList<>();
        page.onConsoleMessage(message -> {
            if (message.text().contains("Content Security Policy")) {
                cspViolations.add(message.text());
            }
        });
        openPersonsPage();
        String traceId = toolbar.traceId();
        serveWithCsp("**/peekaboot/ui/dashboard/index.html", "style-src 'self'");

        Response navigation = openTraceDeepLinkToMeasure(traceId, ".pk-gantt-span[data-depth='2']");

        assertThat(navigation.headers())
                .as("the policy reached the document under test")
                .containsEntry("content-security-policy", "style-src 'self'");
        assertThat(
                        overlay.evaluate(
                                "root => getComputedStyle(root.querySelector('.pk-gantt-span[data-depth=\"1\"] .pk-gantt-name')).paddingLeft"))
                .as("a nested row keeps its indent")
                .isEqualTo("16px");
        assertThat((Boolean) overlay.evaluate("root => {"
                        + "const track = root.querySelector('.pk-gantt-span[data-depth=\"0\"] .pk-gantt-track');"
                        + "return track.querySelector('.pk-gantt-bar').getBoundingClientRect().width"
                        + "  > track.getBoundingClientRect().width * 0.9; }"))
                .as("the root span's bar spans its track")
                .isTrue();
        overlay.click(".pk-gantt-span[data-depth='1'] .pk-gantt-name__toggle");
        assertThat(
                        overlay.evaluate(
                                "root => getComputedStyle(root.querySelector('.pk-gantt-span[data-depth=\"1\"] .pk-span-panel--attrs')).marginLeft"))
                .as("its attributes panel sits under its name")
                .isEqualTo("40px");
        assertThat(
                        overlay.evaluate(
                                "root => getComputedStyle(root.querySelector('.pk-gantt-span[data-depth=\"2\"]')).backgroundSize"))
                .as("a span two levels down draws two indent guides")
                .isEqualTo("32px 100%");
        overlay.click(".pk-gantt-legend__button");
        assertThat((Boolean) overlay.evaluate("root => {"
                        + "const filteredOut = root.querySelector('.pk-gantt-span--filtered-out');"
                        + "return filteredOut !== null && getComputedStyle(filteredOut).display === 'none'; }"))
                .as("pressing a type hides the rows it does not match, with no style attribute")
                .isTrue();
        assertThat(cspViolations).isEmpty();

        // style-src-attr falls back to style-src, so a parsed style attribute is refused
        // while the element.style writes the gantt uses go through.
        assertThat(page.evaluate("""
                        () => {
                            const probe = document.createElement('div');
                            probe.setAttribute('style', 'width: 99px');
                            document.body.appendChild(probe);
                            const width = getComputedStyle(probe).width;
                            probe.remove();
                            return width;
                        }
                        """))
                .as("a style attribute is dropped, so the policy is in force")
                .isNotEqualTo("99px");
    }

    /**
     * On a phone-sized viewport a row wraps rather than splitting one line three ways, so it
     * stays inside the viewport and the track keeps a usable width.
     */
    @Test
    void ganttRowsFitANarrowViewport() {
        page.setViewportSize(375, 667);
        openOverlayFromToolbar();
        overlay.waitFor(".pk-gantt-row");

        Boolean rowFits = (Boolean) overlay.evaluate("root => {"
                + "const row = root.querySelector('.pk-gantt-row');"
                + "return row.scrollWidth <= row.clientWidth && row.getBoundingClientRect().right <= 375.5; }");
        assertThat(rowFits).as("the row stays inside the viewport").isTrue();
        assertThat(((Number)
                                overlay.evaluate(
                                        "root => root.querySelector('.pk-gantt-row .pk-gantt-track').getBoundingClientRect().width"))
                        .doubleValue())
                .as("the track keeps a usable width")
                .isGreaterThan(40.0);
        assertThat((Boolean) overlay.evaluate("root => {"
                        + "const toolbar = root.querySelector('.pk-gantt-toolbar');"
                        + "const buttons = [...root.querySelectorAll('.pk-gantt-legend__button')];"
                        + "return buttons.length > 0 && toolbar.scrollWidth <= toolbar.clientWidth"
                        + "  && buttons.every(button => button.getBoundingClientRect().right <= 375.5"
                        + "    && button.getBoundingClientRect().height >= 24); }"))
                .as("the legend wraps inside the viewport and its buttons keep the 24px target")
                .isTrue();
    }

    /**
     * A query span deep in the tree keeps its whole name beside its chips. The name column
     * sizes to the widest row's own indent, name and chips, capped at 40% of the tab, so a
     * name several levels down is not squeezed by the indent and chips it carries there.
     */
    @Test
    void aDeepQuerySpanKeepsItsWholeName() {
        page.setViewportSize(1280, 800);
        String traceId = storeDeepQueryTrace();

        openTraceDeepLinkToMeasure(traceId, ".pk-span-logs-toggle");

        assertThat(overlay.evaluate("root => [...root.querySelectorAll('.pk-gantt-name__label')]"
                        + ".filter(name => name.scrollWidth > name.clientWidth).map(name => name.textContent)"))
                .as("span names cut short by an ellipsis")
                .isEqualTo(List.of());
    }

    /**
     * Badges never shrink, so a row carrying more of them than its name cell holds would zero
     * the name. The name's floor keeps it painted however many the row carries.
     */
    @Test
    void aRowFullOfBadgesStillPaintsItsName() {
        page.setViewportSize(1280, 800);
        String traceId = storeDeepQueryTrace();
        String row = ".pk-gantt-row[data-span-id='query']";
        openTraceDeepLinkToMeasure(traceId, row + " .pk-span-logs-toggle");

        double nameWidth = ((Number) overlay.evaluate("""
                        (root, row) => {
                            const name = root.querySelector(row + ' .pk-gantt-name__text');
                            const cell = name.closest('.pk-gantt-name');
                            for (let i = 0; i < 12; i++) {
                                const badge = document.createElement('span');
                                badge.className = 'pk-badge pk-badge--warn';
                                badge.textContent = 'REPEATED QUERY';
                                cell.append(badge);
                            }
                            return name.getBoundingClientRect().width;
                        }
                        """, row)).doubleValue();

        assertThat(nameWidth).as("the span name's painted width").isPositive();
    }

    /**
     * The 40% cap holds even against a single span whose name alone dwarfs it: the name
     * column's {@code fit-content(40%)} still gives up no more than that share of the
     * gantt's own width, leaving the rest of the name to the ellipsis - a column sized to
     * {@code max-content} instead would grow past the cap to fit the whole name.
     */
    @Test
    void theNameColumnNeverExceeds40PercentOfTheGanttsWidth() {
        page.setViewportSize(1280, 800);
        String traceId = TestSpans.newTraceId();
        traceStore.addSpan(TestSpans.span(traceId, "root")
                .named("x".repeat(200))
                .kind(Span.Kind.SERVER)
                .at(0, 10)
                .build());

        openTraceDeepLinkToMeasure(traceId, ".pk-gantt-name__label");

        BoundingBox nameCellBox =
                page.locator(TraceOverlay.HOST + " .pk-gantt-name").first().boundingBox();
        BoundingBox ganttBox = page.locator(TraceOverlay.HOST + " .pk-gantt").boundingBox();

        assertThat(nameCellBox.width)
                .as("name column width stays within 40% of the gantt's own content width")
                .isLessThanOrEqualTo(ganttBox.width * 0.4 + 1);
        assertThat((Boolean) overlay.evaluate("root => {"
                        + "const name = root.querySelector('.pk-gantt-name__label');"
                        + "return name.scrollWidth > name.clientWidth; }"))
                .as("the 200-character name is the one that ellipses")
                .isTrue();
    }

    /**
     * Below 768px a row gives its name and chips the whole width and puts the track and the
     * duration on the line under them, so neither the name nor the track is squeezed out.
     */
    @Test
    void aNarrowViewportGivesEachSpanNameALineOfItsOwn() {
        page.setViewportSize(375, 667);
        String traceId = storeDeepQueryTrace();

        openTraceDeepLinkToMeasure(traceId, ".pk-span-logs-toggle");

        assertThat(overlay.evaluate("""
                root => [...root.querySelectorAll('.pk-gantt-row')].every(row => {
                    const name = row.querySelector('.pk-gantt-name').getBoundingClientRect();
                    const track = row.querySelector('.pk-gantt-track').getBoundingClientRect();
                    return Math.abs(name.width - row.getBoundingClientRect().width) < 1 && track.top >= name.bottom;
                })
                """)).isEqualTo(true);
    }

    /** The query panel hands the dashboard's locale to the statement it shows. */
    @Test
    void theQueryPanelCountsOmittedParameterSetsInTheDashboardLocale() {
        SqlStatement cappedBatch = new SqlStatement("insert 1", null, List.of(List.of("1")), 1234, false);
        String cappedBatchSpan = trace(span("a").statement(cappedBatch)).json();

        Object note = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg), {locale: 'de-DE'});
                container.querySelector('.pk-gantt-all-details').click();
                return container.querySelector('.pk-span-panel--query .pk-sql__params-omitted').textContent;
            })()
            """, cappedBatchSpan);

        assertThat(note).isEqualTo("1.234 parameter sets omitted");
    }

    /** A data-store statement is plain text, whatever the store; the SQL one keeps its controls. */
    @Test
    void theQueryPanelOffersNoSqlControlsForADataStoreStatement() {
        String queries = trace(span("root")
                        .children(
                                span("micrometer")
                                        .tag("db.system", "redis")
                                        .callType(CallType.DATA_STORE)
                                        .statement(statement("GET key<a>")),
                                span("otel")
                                        .tag("db.system.name", "redis")
                                        .callType(CallType.DATA_STORE)
                                        .statement(statement("GET key<b>")),
                                span("mongo")
                                        .tag("db.system.name", "mongodb")
                                        .callType(CallType.DATA_STORE)
                                        .statement(statement("{find: 1}")),
                                span("sql")
                                        .tag("db.system", "h2")
                                        .callType(CallType.SQL)
                                        .statement(statement("SELECT 1"))))
                .json();

        Object panels = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg), {sqlStudioLink: () => document.createElement('a')});
                container.querySelector('.pk-gantt-all-details').click();
                return Array.from(container.querySelectorAll('.pk-span-panel--query')).map(panel =>
                    panel.querySelector('.pk-code-block').textContent + '|' + panel.querySelectorAll('button, a').length);
            })()
            """, queries);

        assertThat(panels).isEqualTo(List.of("GET key<a>|0", "GET key<b>|0", "{find: 1}|0", "SELECT 1|2"));
    }

    @Test
    void aRedisStatementIsAsWideAsASqlOne() {
        openTraceDeepLink(stored(id -> List.of(
                TraceShapes.httpRoot(id, "/orders").at(0, 20).build(),
                TraceShapes.query(id, "sql", "root", "h2", "SELECT 1").at(1, 1).build(),
                TraceShapes.query(id, "redis", "root", "redis", "GET key<k>")
                        .at(3, 1)
                        .build())));
        overlay.waitFor("#pk-gantt-rows");
        for (String span : List.of("sql", "redis")) {
            overlay.click(".pk-gantt-row[data-span-id='" + span + "'] .pk-span-query-toggle");
        }

        Object widths = overlay.evaluate("root => ['sql', 'redis'].map(id =>"
                + " root.querySelector(`#pk-span-query-${id} .pk-code-block`).getBoundingClientRect().width)");

        assertThat((List<?>) widths)
                .hasSize(2)
                .satisfies(both -> assertThat(both.get(1)).isEqualTo(both.get(0)));
    }

    /**
     * The Spans tab renders the facts the backend serves rather than re-deriving them from
     * tags and names: the query row's row count is {@code span.rowCount}, which the backend
     * pairs onto the query span itself (left off the button, and the query panel gets no row
     * count chip at all, for a count that did not parse, even where the result set's own tag
     * is right there), an error bar follows {@code span.status} alone, and every tag on the
     * span is shown - the backend already keeps the statement tags out, so the tab does not
     * sniff for them. Also the one place the locale passed to {@code m.render} is pinned on
     * both the button ("N result rows") and the query panel's own chip ("N rows"): rendered
     * in de-DE, 12345 reads "12.345" in either.
     */
    @Test
    void spansTabTrustsTheBackendsSpanFacts() {
        SqlStatement query = statement("select * from orders");
        Map<String, String> traces = Map.of(
                "rows1234", trace(span("a").statement(query).rowCount(1234)).json(),
                "row1", trace(span("g").statement(query).rowCount(1)).json(),
                "noRowCount", trace(span("h").statement(query)).json(),
                "resultSet", trace(span("b").tag("jdbc.row-count", "3")).json(),
                "rows12345", trace(span("f").statement(query).rowCount(12345)).json(),
                "failed", trace(span("c").status(SpanStatus.ERROR)).json(),
                "okWithAnException",
                        trace(span("d")
                                        .status(SpanStatus.OK)
                                        .exception(new SpanExceptionInfo(
                                                "ignored", "ignored", null, List.of(), List.of())))
                                .json(),
                "tagged",
                        trace(span("e").tag("db.system", "h2").tag("db.statement", "SELECT 1"))
                                .json());

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const rendered = (name, locale) => {
                    const container = document.createElement('div');
                    m.render(container, JSON.parse(arg[name]), {locale});
                    container.querySelector('.pk-gantt-all-details').click();
                    return container;
                };
                const queryButton = (name, locale) => rendered(name, locale).querySelector('.pk-span-query-toggle')?.textContent ?? null;
                const panelRowCount = (name, locale) => rendered(name, locale).querySelector('.pk-span-panel--query .pk-span-row-count')?.textContent ?? null;
                const errorBar = name => rendered(name).querySelector('.pk-gantt-bar').className.includes('--error');
                const tagKeys = name => Array.from(rendered(name).querySelectorAll('.pk-span-tags__key')).map(el => el.textContent);
                return [
                    queryButton('rows1234'),
                    panelRowCount('rows1234'),
                    queryButton('row1'),
                    queryButton('noRowCount'),
                    !!rendered('resultSet').querySelector('.pk-span-query-toggle'),
                    queryButton('rows12345', 'de-DE'),
                    panelRowCount('rows12345', 'de-DE'),
                    errorBar('failed'),
                    errorBar('okWithAnException'),
                    tagKeys('tagged').join(',')
                ];
            })()
            """, traces);

        @SuppressWarnings("unchecked")
        List<Object> spanFacts = (List<Object>) facts;
        assertThat(spanFacts)
                .containsExactly(
                        "1 query, 1,234 result rows",
                        "1,234 rows",
                        "1 query, 1 result row",
                        "1 query",
                        false,
                        "1 query, 12.345 result rows",
                        "12.345 rows",
                        true,
                        false,
                        "db.statement,db.system");
    }

    /**
     * A span's tags show their full keys, in key order. A query span carries several keys
     * that end in the same word (db.system.name, db.operation.name, jdbc.datasource.name),
     * which a key shortened to its last segment renders as three indistinguishable "name"s,
     * and the backend's tag map carries no order of its own.
     */
    @Test
    void spanTagsShowTheirFullKeysInKeyOrder() {
        String querySpan = trace(span("a")
                        .tag("jdbc.datasource.name", "sample_app_db")
                        .tag("db.system.name", "postgresql")
                        .tag("db.operation.name", "SELECT"))
                .json();

        Object keys = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                container.querySelector('.pk-gantt-all-details').click();
                return Array.from(container.querySelectorAll('.pk-span-tags__key')).map(el => el.textContent);
            })()
            """, querySpan);

        @SuppressWarnings("unchecked")
        List<String> tagKeys = (List<String>) keys;
        assertThat(tagKeys).containsExactly("db.operation.name", "db.system.name", "jdbc.datasource.name");
    }

    /**
     * Key order is code-point order, the one the Request tab sorts headers by: the browser's
     * collation would put "a.token" before "B.cache", and two readers must not see the same
     * trace's tags in different orders.
     */
    @Test
    void spanTagsAreInCodePointOrderNotTheBrowsersCollation() {
        String unsortedTags = trace(
                        span("a").tag("a.token", "1").tag("B.cache", "2").tag("_internal", "3"))
                .json();

        Object keys = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                container.querySelector('.pk-gantt-all-details').click();
                return Array.from(container.querySelectorAll('.pk-span-tags__key')).map(el => el.textContent);
            })()
            """, unsortedTags);

        @SuppressWarnings("unchecked")
        List<String> tagKeys = (List<String>) keys;
        assertThat(tagKeys).containsExactly("B.cache", "_internal", "a.token");
    }

    /**
     * The gantt's subtree toggle: collapsing the root hides every deeper row and flips the
     * control's own state, so a screen reader and the eye agree. Measured on rows rather than
     * on the button, since hiding is what the reader came for.
     */
    @Test
    void collapsingASpanHidesItsSubtreeAndSaysSo() {
        openOverlayFromToolbar();
        overlay.waitFor("#pk-gantt-rows .pk-gantt-toggle");

        int allRows = visibleGanttRows();
        assertThat(allRows)
                .as("a nested tree is what makes a collapse observable")
                .isGreaterThan(1);

        overlay.click("#pk-gantt-rows .pk-gantt-toggle");

        assertThat(visibleGanttRows()).isEqualTo(1);
        assertThat(overlay.evaluate(
                        "root => root.querySelector('#pk-gantt-rows .pk-gantt-toggle').getAttribute('aria-expanded')"))
                .isEqualTo("false");
        assertThat(overlay.text("#pk-gantt-rows .pk-gantt-toggle"))
                .as("the chevron is drawn in CSS, so there is no glyph to announce over the label")
                .isEmpty();

        overlay.click("#pk-gantt-rows .pk-gantt-toggle");

        assertThat(visibleGanttRows()).isEqualTo(allRows);
    }

    /**
     * A row's toggles keep one name and carry their state in aria-expanded, so a screen reader
     * announces the state once and never against the name ("Collapse child spans, collapsed").
     */
    @Test
    void spanRowTogglesKeepOneNameAndCarryTheirStateInAriaExpanded() {
        String queryWithAChild = trace(
                        span("a").statement(statement("select 1")).children(span("b")))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const subtree = container.querySelector('.pk-gantt-toggle');
                const query = container.querySelector('.pk-span-query-toggle');
                const state = control => `${control.getAttribute('aria-label')}|${control.getAttribute('aria-expanded')}`;
                const before = [state(subtree), state(query)];
                subtree.click();
                query.click();
                return [...before, state(subtree), state(query)];
            })()
            """, queryWithAChild);

        assertThat(facts)
                .isEqualTo(List.of(
                        "Child spans|true",
                        "1 query for this span|false",
                        "Child spans|false",
                        "1 query for this span|true"));
    }

    /**
     * An open details panel belongs to its span's entry, so it hides and returns with that
     * span: collapsing an ancestor takes it away, expanding the ancestor brings it back still
     * open, and a collapsed span in between keeps its own subtree hidden throughout.
     */
    @Test
    void collapsingASpanTakesItsDescendantsOpenDetailsWithIt() {
        String threeLevels = trace(span("root").children(span("mid").children(span("leaf")), span("sibling")))
                .json();

        Object states = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const entry = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`).closest('.pk-gantt-span');
                const toggle = id => entry(id).querySelector('.pk-gantt-toggle');
                const state = id => entry(id).style.display === 'none' ? 'hidden'
                    : entry(id).classList.contains('pk-gantt-span--open') ? 'open' : 'shown';
                const snapshot = () => ['mid', 'leaf', 'sibling'].map(state).join(',');
                entry('leaf').querySelector('.pk-gantt-name__toggle').click();
                const opened = snapshot();
                toggle('root').click();
                const rootCollapsed = snapshot();
                toggle('root').click();
                const rootExpanded = snapshot();
                toggle('mid').click();
                toggle('root').click();
                toggle('root').click();
                const midStillCollapsed = snapshot();
                return [opened, rootCollapsed, rootExpanded, midStillCollapsed];
            })()
            """, threeLevels);

        @SuppressWarnings("unchecked")
        List<String> stateSnapshots = (List<String>) states;
        assertThat(stateSnapshots)
                .containsExactly("shown,open,shown", "hidden,hidden,hidden", "shown,open,shown", "shown,hidden,shown");
    }

    /**
     * The track is the widest part of a row, so a pointer opens the details from there as
     * well as from the name. An event marker on the track is a control of its own and does
     * not, and a click on the bar counts as a click on the track.
     */
    @Test
    void clickingASpansTrackTogglesItsDetails() {
        String spanWithAnEvent =
                trace(span("a").event("exception", Instant.EPOCH.plusMillis(5))).json();

        Object states = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const entry = container.querySelector('.pk-gantt-span');
                const open = () => entry.classList.contains('pk-gantt-span--open')
                    && entry.querySelector('.pk-gantt-name__toggle').getAttribute('aria-expanded') === 'true';
                const states = [];
                entry.querySelector('.pk-gantt-track').click();
                states.push(open());
                entry.querySelector('.pk-gantt-event-marker').click();
                states.push(open());
                entry.querySelector('.pk-gantt-bar').click();
                states.push(open());
                return states;
            })()
            """, spanWithAnEvent);

        @SuppressWarnings("unchecked")
        List<Object> trackClickStates = (List<Object>) states;
        assertThat(trackClickStates).containsExactly(true, true, false);
    }

    /**
     * A span's call type is its icon's and its bar's colour, keyed by a legend of only the types
     * the trace has. Colour never carries it alone: the icon's shape and the name button's
     * accessible name say it too, and the details panel still names the span's kind. A type the
     * tab does not know, or an older server's span without one, reads as app code rather than
     * as a colour with no legend entry.
     */
    @Test
    void spanCallTypesAreColouredIconedAndKeyedByTheLegend() {
        String everyType = trace(span("a")
                        .name("GET /people")
                        .kind(Span.Kind.SERVER)
                        .callType(CallType.INCOMING)
                        .children(
                                span("b")
                                        .name("http get")
                                        .kind(Span.Kind.CLIENT)
                                        .callType(CallType.OUTGOING),
                                span("c").name("SELECT person").callType(CallType.SQL),
                                span("d").name("redis get").callType(CallType.DATA_STORE),
                                span("e").name("kafka send").callType(CallType.MESSAGING),
                                span("f").name("nightly job").callType(CallType.BACKGROUND),
                                span("g").name("PersonService.find").callType(CallType.APP_CODE),
                                span("h").name("from a newer server"),
                                span("i").name("from an older server")))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                const trace = JSON.parse(arg);
                // no record can hold a type the backend has yet to learn, or lack one
                const children = trace.data.rootSpan.children;
                children[6].callType = 'SOMETHING_NEW';
                delete children[7].callType;
                m.render(container, trace);
                container.querySelector('.pk-gantt-all-details').click();
                const entry = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`).closest('.pk-gantt-span');
                const icons = id => Array.from(entry(id).querySelectorAll('.pk-gantt-row svg'));
                const iconIsHidden = id => icons(id).length === 1 && icons(id)[0].getAttribute('aria-hidden') === 'true';
                const ids = ['a', 'b', 'c', 'd', 'e', 'f', 'g', 'h', 'i'];
                return [
                    Array.from(container.querySelectorAll('.pk-gantt-legend__item')).map(el => el.textContent).join(','),
                    container.querySelector('.pk-gantt-legend').getAttribute('aria-label'),
                    ids.map(id => Array.from(entry(id).classList).find(name => name.startsWith('pk-gantt-type--'))).join(','),
                    ids.every(iconIsHidden),
                    ids.map(id => entry(id).querySelector('.pk-gantt-name__toggle').getAttribute('aria-label')).join(' | '),
                    entry('b').querySelector('.pk-span-details__kind').textContent,
                    container.querySelectorAll('.pk-gantt-kind').length === 0
                ];
            })()
            """, everyType);

        @SuppressWarnings("unchecked")
        List<Object> callTypeFacts = (List<Object>) facts;
        assertThat(callTypeFacts)
                .containsExactly(
                        "Incoming request,Outgoing call,SQL,Data store,Messaging,Background,App code",
                        "Call types",
                        "pk-gantt-type--incoming,pk-gantt-type--outgoing,pk-gantt-type--sql,pk-gantt-type--data-store,"
                                + "pk-gantt-type--messaging,pk-gantt-type--background,pk-gantt-type--app-code,"
                                + "pk-gantt-type--app-code,pk-gantt-type--app-code",
                        true,
                        "GET /people, Incoming request | http get, Outgoing call | SELECT person, SQL"
                                + " | redis get, Data store | kafka send, Messaging | nightly job, Background"
                                + " | PersonService.find, App code | from a newer server, App code"
                                + " | from an older server, App code",
                        "Client span",
                        true);
    }

    /**
     * Background work is drawn as diagonal stripes of app code's grey, so it differs from app
     * code by pattern and not by colour alone. The gradient is a class rule, so the CSP holds.
     */
    @Test
    void aBackgroundSpansBarIsStripedWhereAnAppCodeBarIsSolid() {
        String twoTypes = trace(span("a")
                        .name("GET /people")
                        .kind(Span.Kind.SERVER)
                        .callType(CallType.INCOMING)
                        .children(
                                span("b").name("nightly job").callType(CallType.BACKGROUND),
                                span("c").name("PersonService.find").callType(CallType.APP_CODE)))
                .json();

        openBlankFixture();
        page.addStyleTag(new Page.AddStyleTagOptions().setUrl(contextPath() + "/peekaboot/ui/assets/tokens.css"));
        page.addStyleTag(new Page.AddStyleTagOptions().setUrl(contextPath() + "/peekaboot/ui/assets/components.css"));
        page.addStyleTag(
                new Page.AddStyleTagOptions().setUrl(contextPath() + "/peekaboot/ui/trace-detail/trace-detail.css"));
        Object bars = importModuleIntoOpenPage("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                document.body.appendChild(container);
                m.render(container, JSON.parse(arg));
                const bar = id => getComputedStyle(container.querySelector(
                    `.pk-gantt-row[data-span-id="${id}"] .pk-gantt-bar`));
                const appCodeGrey = getComputedStyle(container.querySelector(
                    '.pk-gantt-row[data-span-id="c"] .pk-gantt-type-icon')).color;
                return [bar('b').backgroundImage, bar('b').backgroundColor, bar('c').backgroundImage, appCodeGrey];
            })()
            """, twoTypes);

        @SuppressWarnings("unchecked")
        List<String> facts = (List<String>) bars;
        assertThat(facts.get(0))
                .as("background's bar is stripes of app code's grey")
                .startsWith("repeating-linear-gradient(135deg, " + facts.get(3));
        assertThat(facts.get(1)).as("with no solid fill under them").isEqualTo("rgba(0, 0, 0, 0)");
        assertThat(facts.get(2)).as("app code's bar is solid").isEqualTo("none");
    }

    /**
     * The icon of an SQL or data store span names the system on hover, as a title inside the SVG
     * (no style attribute, so the CSP holds), and the name button's accessible name ends in it, since
     * the icon itself stays hidden from assistive technology. A span without a system says nothing.
     */
    @Test
    void aDataStoreIconNamesItsSystemOnHover() {
        String payload = trace(span("a")
                        .name("GET /people")
                        .kind(Span.Kind.SERVER)
                        .callType(CallType.INCOMING)
                        .children(
                                span("b")
                                        .name("redis get")
                                        .callType(CallType.DATA_STORE)
                                        .call(new DataStoreTarget(Attributed.fromSpan("Redis"), null, null)),
                                span("c")
                                        .name("SELECT person")
                                        .callType(CallType.SQL)
                                        .call(new SqlTarget(Attributed.fromSpan("MySQL"), null, null, null)),
                                span("d").name("unknown store").callType(CallType.DATA_STORE)))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const toggle = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"] .pk-gantt-name__toggle`);
                const icon = id => toggle(id).querySelector('svg');
                const title = id => icon(id).querySelector('title')?.textContent ?? null;
                return [
                    title('b'), toggle('b').getAttribute('aria-label'),
                    title('c'), toggle('c').getAttribute('aria-label'),
                    title('d'), toggle('d').getAttribute('aria-label'),
                    icon('b').hasAttribute('style') || icon('b').querySelector('[style]') !== null
                ];
            })()
            """, payload);

        assertThat(facts)
                .isEqualTo(Arrays.asList(
                        "Data store · Redis",
                        "redis get, Data store, Redis",
                        "SQL · MySQL",
                        "SELECT person, SQL, MySQL",
                        null,
                        "unknown store, Data store",
                        false));
    }

    /**
     * The legend lists only the call types the trace has, in legend order whatever order the
     * spans come in: a type with no span would be a key to a colour nobody can see.
     */
    @Test
    void theLegendListsOnlyThePresentCallTypesInLegendOrder() {
        String someTypes = trace(span("a")
                        .name("GET /people")
                        .kind(Span.Kind.SERVER)
                        .callType(CallType.INCOMING)
                        .children(
                                span("b").name("nightly job").callType(CallType.BACKGROUND),
                                span("c").name("SELECT person").callType(CallType.SQL)))
                .json();

        Object legend = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                return Array.from(container.querySelectorAll('.pk-gantt-legend__item')).map(el => el.textContent).join(',');
            })()
            """, someTypes);

        assertThat(legend).isEqualTo("Incoming request,SQL,Background");
    }

    /**
     * A request whose handler calls a service that queries, a data store and a render: an SQL call
     * and a data store call under app code, so each type's ancestors and its unrelated siblings are
     * distinct.
     */
    private static List<SpanData> filterableTrace(String traceId) {
        return List.of(
                TraceShapes.httpRoot(traceId, "/people").at(0, 40).build(),
                TraceShapes.handler(traceId, "root").at(1, 38).build(),
                TestSpans.span(traceId, "service")
                        .parent("handler")
                        .named("PersonService.find")
                        .at(2, 20)
                        .build(),
                TraceShapes.query(traceId, "query", "service", "postgresql", "select * from person")
                        .named("SELECT person")
                        .at(3, 5)
                        .build(),
                TraceShapes.query(traceId, "dataStore", "handler", "redis", "get person:1")
                        .named("redis get")
                        .at(25, 3)
                        .build(),
                TestSpans.span(traceId, "render")
                        .parent("handler")
                        .named("render people")
                        .at(30, 5)
                        .build());
    }

    /** Opens {@link #filterableTrace} on the Spans tab with {@code query} ("?type=DATA_STORE", say) and returns its id. */
    private String openFilterableTrace(String query) {
        String traceId = stored(SpansTabIT::filterableTrace);
        openTraceDeepLink(traceId, "/spans" + query);
        overlay.waitFor("#pk-gantt-rows .pk-gantt-row");
        return traceId;
    }

    /** Each rendered row's state as the reader sees it: hidden, context (shown dimmed) or match. */
    @SuppressWarnings("unchecked")
    private Map<String, String> rowStates() {
        return (Map<String, String>) overlay.evaluate("""
                root => Object.fromEntries([...root.querySelectorAll('#pk-gantt-rows .pk-gantt-span')].map(entry => [
                    entry.querySelector('.pk-gantt-row').dataset.spanId,
                    !entry.checkVisibility() ? 'hidden' : entry.classList.contains('pk-gantt-span--context') ? 'context' : 'match']))
                """);
    }

    @SuppressWarnings("unchecked")
    private List<String> pressedTypes() {
        return (List<String>) overlay.evaluate("""
                root => [...root.querySelectorAll('.pk-gantt-legend__button[aria-pressed="true"]')].map(button => button.dataset.callType)
                """);
    }

    private void pressType(String callType) {
        overlay.click(".pk-gantt-legend__button[data-call-type='" + callType + "']");
    }

    /** The URL as the reader sees it: the hash's comma is percent-encoded on the wire. */
    private String decodedUrl() {
        return URLDecoder.decode(page.url(), StandardCharsets.UTF_8);
    }

    @Test
    void pressingATypeShowsItsSpansAndDimsTheirAncestors() {
        openFilterableTrace("");

        pressType("SQL");

        assertThat(rowStates())
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "root", "context",
                        "handler", "context",
                        "service", "context",
                        "query", "match",
                        "dataStore", "hidden",
                        "render", "hidden"));
        assertThat(pressedTypes()).containsExactly("SQL");
    }

    @Test
    void twoTypesShowTheirUnion() {
        openFilterableTrace("");

        pressType("DATA_STORE");
        pressType("SQL");

        assertThat(rowStates())
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "root", "context",
                        "handler", "context",
                        "service", "context",
                        "query", "match",
                        "dataStore", "match",
                        "render", "hidden"));
        assertThat(pressedTypes()).containsExactlyInAnyOrder("SQL", "DATA_STORE");
        assertThat(decodedUrl()).endsWith("/spans?type=SQL,DATA_STORE");
    }

    @Test
    void pressingAgainClearsTheFilter() {
        openFilterableTrace("");

        pressType("SQL");
        pressType("SQL");

        assertThat(rowStates().values()).containsOnly("match");
        assertThat(pressedTypes()).isEmpty();
        assertThat(page.url()).doesNotContain("type=");
    }

    /** A hidden row stays hidden when its parent re-expands: setSubtreeVisible clears the inline display, so the class rule has to win. */
    @Test
    void contextRowsCanStillBeExpanded() {
        openFilterableTrace("?type=SQL");
        String handlerToggle = ".pk-gantt-row[data-span-id='handler'] .pk-gantt-toggle";

        overlay.click(handlerToggle);
        assertThat(rowStates())
                .as("collapsing a context row hides what it holds")
                .containsEntry("handler", "context")
                .containsEntry("service", "hidden")
                .containsEntry("query", "hidden");
        overlay.click(handlerToggle);

        assertThat(rowStates())
                .as("expanding it shows the match again and leaves the filtered-out rows hidden")
                .containsEntry("service", "context")
                .containsEntry("query", "match")
                .containsEntry("dataStore", "hidden")
                .containsEntry("render", "hidden");
    }

    @Test
    void theFilterRoundTripsThroughTheUrl() {
        openPersonsPage();
        String traceId = toolbar.traceId();
        awaitTrace(traceId, "trace => (trace.data.queries || []).length > 0");

        openTraceDeepLink(traceId, "/spans?type=SQL,INCOMING");
        overlay.waitFor("#pk-gantt-rows .pk-gantt-row");

        assertThat(pressedTypes()).containsExactlyInAnyOrder("INCOMING", "SQL");
        pressType("INCOMING");
        assertThat(pressedTypes()).containsExactly("SQL");
        assertThat(decodedUrl()).endsWith("#traces/" + traceId + "/spans?type=SQL");
    }

    @Test
    void pressingATypeKeepsTheRootParam() {
        openFilterableTrace("?root=handler");

        pressType("DATA_STORE");

        assertThat(decodedUrl()).endsWith("/spans?root=handler&type=DATA_STORE");
        pressType("DATA_STORE");
        assertThat(decodedUrl()).endsWith("/spans?root=handler");
    }

    @Test
    void aTypeNotInTheScopedTreeIsIgnored() {
        openFilterableTrace("?root=service&type=DATA_STORE");

        assertThat(pressedTypes()).isEmpty();
        assertThat(rowStates().values()).containsOnly("match");
        assertThat(decodedUrl()).endsWith("/spans?root=service&type=DATA_STORE");
    }

    @Test
    void onlyUnknownTypesFilterNothing() {
        openFilterableTrace("?type=SOMETHING_NEW,OTHER");

        assertThat(pressedTypes()).isEmpty();
        assertThat(rowStates().values()).containsOnly("match");
        assertThat(decodedUrl()).endsWith("/spans?type=SOMETHING_NEW,OTHER");
    }

    @Test
    void anUnknownTypeParamIsIgnored() {
        openFilterableTrace("?type=SOMETHING_NEW,SQL,SQL,MESSAGING");

        assertThat(pressedTypes()).containsExactly("SQL");
        assertThat(rowStates()).containsEntry("query", "match").containsEntry("dataStore", "hidden");
    }

    @Test
    void jumpingToAHiddenSpanFromTheQueriesTabClearsTheFilter() {
        String traceId = openFilterableTrace("?type=DATA_STORE");
        assertThat(rowStates()).containsEntry("query", "hidden");

        overlay.openTab("queries");
        overlay.waitFor(".pk-query-item .pk-span-tree-link[data-span-id='query']");
        overlay.click(".pk-query-item .pk-span-tree-link[data-span-id='query']");

        assertThat(awaitJumpLanding()).containsEntry("flashed", "query").containsEntry("visible", true);
        assertThat(pressedTypes()).isEmpty();
        assertThat(page.url()).contains("#traces/" + traceId + "/spans").doesNotContain("type=");
    }

    @Test
    void jumpingToAHiddenSpanFromAHotspotClearsTheFilter() {
        openFilterableTrace("?type=DATA_STORE");
        @SuppressWarnings("unchecked")
        List<String> hiddenHotspots = (List<String>) overlay.evaluate("""
                root => [...root.querySelectorAll('.pk-gantt-hotspot')].map(hotspot => hotspot.dataset.spanId)
                    .filter(spanId => !root.querySelector(`.pk-gantt-row[data-span-id="${spanId}"]`).checkVisibility())
                """);
        assertThat(hiddenHotspots).as("a hotspot whose span the filter hides").isNotEmpty();

        overlay.click(".pk-gantt-hotspot[data-span-id='" + hiddenHotspots.getFirst() + "']");

        assertThat(awaitJumpLanding())
                .containsEntry("flashed", hiddenHotspots.getFirst())
                .containsEntry("visible", true);
        assertThat(page.url()).doesNotContain("type=");
    }

    @Test
    void aDeepLinkToAHiddenSpanClearsTheFilter() {
        openFilterableTrace("?type=DATA_STORE&span=query");

        assertThat(awaitJumpLanding()).containsEntry("flashed", "query").containsEntry("visible", true);
        assertThat(pressedTypes()).isEmpty();
        assertThat(page.url()).doesNotContain("type=");
    }

    /** What the module does when asked to reveal a hidden row, whatever drives it: the filter clears and the view hears of it. */
    @Test
    void revealingAHiddenRowClearsTheFilterThroughTheView() {
        String trace = trace(span("a")
                        .name("GET /people")
                        .kind(Span.Kind.SERVER)
                        .callType(CallType.INCOMING)
                        .children(
                                span("b").name("SELECT person").callType(CallType.SQL),
                                span("c").name("redis get").callType(CallType.DATA_STORE)))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                const published = [];
                m.render(container, JSON.parse(arg),
                    {filters: {root: 'a', type: 'DATA_STORE'}, setFilters: next => published.push(next)});
                const row = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`);
                const before = row('b').closest('.pk-gantt-span').classList.contains('pk-gantt-span--filtered-out');
                m.revealRow(row('b'));
                return [before, row('b').closest('.pk-gantt-span').classList.contains('pk-gantt-span--filtered-out'), published];
            })()
            """, trace);

        assertThat(facts).isEqualTo(List.of(true, false, List.of(Map.of("root", "a"))));
    }

    /** The match is under a collapsed async entry: opening what is above it is what shows it. */
    @Test
    void aMatchInsideACollapsedAsyncSubtreeIsShownByOpeningItsAncestors() {
        String traceId = stored(TraceShapes::asyncQuery);
        openTraceDeepLink(traceId, "/spans?type=SQL");
        overlay.waitFor("#pk-gantt-rows .pk-gantt-row");

        assertThat(rowStates())
                .containsEntry("async-query", "match")
                .containsEntry("enrich", "context")
                .containsEntry("async-task", "context")
                .containsEntry("handler", "context");
        assertThat(
                        overlay.evaluate(
                                "root => root.querySelector('.pk-gantt-span--async .pk-gantt-toggle').getAttribute('aria-expanded')"))
                .isEqualTo("true");
    }

    @Test
    void showAllDetailsOpensOnlyShownRows() {
        openFilterableTrace("?type=SQL");

        overlay.click(".pk-gantt-all-details");

        assertThat(overlay.evaluate("""
                        root => [...root.querySelectorAll('.pk-gantt-span')]
                            .filter(entry => entry.querySelector('.pk-span-panel--open'))
                            .map(entry => entry.querySelector('.pk-gantt-row').dataset.spanId)
                        """)).asList().containsExactlyInAnyOrder("root", "handler", "service", "query");
        assertThat(overlay.text(".pk-gantt-all-details")).isEqualTo("Hide all details");
    }

    @Test
    void theFilterStatusAnnouncesTheCount() {
        openFilterableTrace("");
        assertThat(overlay.text(".pk-gantt-filter-status")).isEmpty();

        pressType("SQL");
        assertThat(overlay.text(".pk-gantt-filter-status")).isEqualTo("1 of 6 spans match");
        assertThat(overlay.evaluate("root => root.querySelector('.pk-gantt-filter-status').getAttribute('role')"))
                .isEqualTo("status");

        pressType("DATA_STORE");
        assertThat(overlay.text(".pk-gantt-filter-status")).isEqualTo("2 of 6 spans match");

        pressType("DATA_STORE");
        pressType("SQL");
        assertThat(overlay.text(".pk-gantt-filter-status")).isEmpty();
    }

    /**
     * An error span says what went wrong where the reader is looking: its name takes the
     * danger colour on the row, following the backend's status verdict like the bar does,
     * its row carries a visible "error" chip, and its details panel leads with the exception
     * class and message the backend recorded, then shows the exception's stack trace, folded
     * as a log's is. A span that recorded neither renders no error section and no chip. The
     * chip is aria-hidden: the name button's accessible name above already ends in ", error".
     */
    @Test
    void anErrorSpansDetailsShowTheExceptionItRecorded() {
        SpanExceptionInfo refused = new SpanExceptionInfo(
                "org.springframework.web.client.ResourceAccessException",
                "Connection refused",
                """
                org.springframework.web.client.ResourceAccessException: Connection refused
                \tat org.peekaboot.app.Client.call(Client.java:1)
                \tat org.springframework.web.client.RestClient.get(RestClient.java:2)
                \tat org.springframework.web.client.RestClient.exchange(RestClient.java:3)""",
                List.of(new Range(2, 4)),
                List.of(new Range(1, 2)));

        String failedCall = trace(span("a")
                        .children(
                                span("b")
                                        .name("http get")
                                        .status(SpanStatus.ERROR)
                                        .exception(refused),
                                span("c").name("ok")))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                container.querySelector('.pk-gantt-all-details').click();
                const entry = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`).closest('.pk-gantt-span');
                const nameToggle = id => entry(id).querySelector('.pk-gantt-name__toggle');
                const erroneous = id => nameToggle(id).classList.contains('pk-gantt-name__toggle--error');
                const errorChips = id => entry(id).querySelectorAll('.pk-span-error-chip');
                return [
                    erroneous('b'),
                    entry('b').querySelector('.pk-span-details__error-class')?.textContent ?? null,
                    entry('b').querySelector('.pk-span-details__error-message')?.textContent ?? null,
                    entry('b').querySelector('.pk-span-details__exception .pk-stack-trace__frame--app')?.textContent ?? null,
                    entry('b').querySelector('.pk-span-details__exception details.pk-stack-trace__hidden summary')?.textContent ?? null,
                    !!entry('b').querySelector('.pk-span-details__exception .pk-stack-trace-reveal'),
                    entry('c').querySelector('.pk-span-details__exception') === null,
                    nameToggle('b').getAttribute('aria-label'),
                    errorChips('b').length,
                    errorChips('b')[0].textContent,
                    errorChips('b')[0].getAttribute('aria-hidden'),
                    erroneous('c'),
                    entry('c').querySelector('.pk-span-details__error') === null,
                    nameToggle('c').getAttribute('aria-label'),
                    errorChips('c').length
                ];
            })()
            """, failedCall);

        @SuppressWarnings("unchecked")
        List<Object> errorFacts = (List<Object>) facts;
        assertThat(errorFacts)
                .containsExactly(
                        true,
                        "org.springframework.web.client.ResourceAccessException",
                        "Connection refused",
                        "\tat org.peekaboot.app.Client.call(Client.java:1)",
                        "2 frames hidden",
                        true,
                        true,
                        "http get, App code, error",
                        1,
                        "error",
                        "true",
                        false,
                        true,
                        "ok, App code",
                        0);
    }

    /**
     * An exception the backend could name neither the class nor the message of (an anonymous
     * class thrown without a message) still shows its stack trace, with no empty danger line
     * standing above it.
     */
    @Test
    void anExceptionWithOnlyAStackTraceShowsTheTraceAlone() {
        SpanExceptionInfo nameless = new SpanExceptionInfo(
                null,
                null,
                "org.peekaboot.app.Jobs$1\n\tat org.peekaboot.app.Jobs.run(Jobs.java:1)",
                List.of(),
                List.of(new Range(1, 2)));

        String namelessFailure = trace(
                        span("a").children(span("b").status(SpanStatus.ERROR).exception(nameless)))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                container.querySelector('.pk-gantt-all-details').click();
                const entry = container.querySelector('.pk-gantt-row[data-span-id="b"]').closest('.pk-gantt-span');
                return [
                    entry.querySelector('.pk-span-details__exception .pk-stack-trace__frame--app')?.textContent ?? null,
                    entry.querySelector('.pk-span-details__error') === null
                ];
            })()
            """, namelessFailure);

        assertThat(facts).isEqualTo(List.of("\tat org.peekaboot.app.Jobs.run(Jobs.java:1)", true));
    }

    /**
     * A span's row is one line; its tags wait in its attributes panel under the row until the
     * reader opens it from the span's name - a query span carries a dozen tags, more than a
     * row can hold alongside every sibling row's own name and bar, so the tree stays the thing
     * on screen by default. The statement is not there: it moved to a query panel of its own
     * (aSpanQueryToggleOpensTheQueryPanelWithItsStatementAndRowCount below), so a span's name
     * click must not reveal it.
     */
    @Test
    void aSpanNameOpensTheAttributesPanelUnderItsRow() {
        openPersonsPage();
        awaitTrace(toolbar.traceId(), "trace => (trace.data.queries || []).length > 0");
        toolbar.openOverlay();
        overlay.waitFor(".pk-span-query-toggle");
        String spanId = (String) overlay.evaluate(
                "root => root.querySelector('.pk-span-query-toggle').closest('.pk-gantt-row').dataset.spanId");
        String nameToggle = ".pk-gantt-row[data-span-id='" + spanId + "'] .pk-gantt-name__toggle";

        assertThat(overlay.evaluate("(root, sel) => root.querySelector(sel).getAttribute('aria-expanded')", nameToggle))
                .isEqualTo("false");
        assertThat(panelOpen("[id='pk-span-attrs-" + spanId + "']"))
                .as("closed until asked for")
                .isFalse();

        overlay.click(nameToggle);

        assertThat(panelOpen("[id='pk-span-attrs-" + spanId + "']")).isTrue();
        assertThat(overlay.evaluate("(root, sel) => root.querySelector(sel).getAttribute('aria-expanded')", nameToggle))
                .isEqualTo("true");
        String panelId = (String)
                overlay.evaluate("(root, sel) => root.querySelector(sel).getAttribute('aria-controls')", nameToggle);
        assertThat(overlay.evaluate(
                        "(root, id) => root.getElementById(id).closest('.pk-gantt-span').querySelector('.pk-gantt-row').dataset.spanId",
                        panelId))
                .as("the name names the panel it opens")
                .isEqualTo(spanId);
        assertThat(((Number) overlay.evaluate(
                                "(root, id) => root.getElementById(id).querySelectorAll('.pk-span-tags__key').length",
                                panelId))
                        .intValue())
                .as("the query span's tags are in its attributes panel")
                .isPositive();
        assertThat((Boolean) overlay.evaluate(
                        "(root, id) => !!root.getElementById(id).querySelector('.pk-code-block')", panelId))
                .as("the statement lives in the query panel, not here")
                .isFalse();

        overlay.click(nameToggle);

        assertThat(panelOpen("[id='pk-span-attrs-" + spanId + "']")).isFalse();
    }

    /**
     * The query panel: opened only by its own "1 query[, N result rows]" toggle, never by the
     * span's name - the counterpart to aSpanNameOpensTheAttributesPanelUnderItsRow above.
     * Carries the statement, and the row count moved here from the row when the backend paired
     * one (spansTabTrustsTheBackendsSpanFacts covers both the with- and without-row-count
     * shapes at the unit level; this is the real-backend, end-to-end open/close proof).
     */
    @Test
    void aSpanQueryToggleOpensTheQueryPanelWithItsStatementAndRowCount() {
        openPersonsPage();
        awaitTrace(toolbar.traceId(), "trace => (trace.data.queries || []).length > 0");
        toolbar.openOverlay();
        overlay.waitFor(".pk-span-query-toggle");
        String spanId = (String) overlay.evaluate(
                "root => root.querySelector('.pk-span-query-toggle').closest('.pk-gantt-row').dataset.spanId");
        String queryToggle = ".pk-gantt-row[data-span-id='" + spanId + "'] .pk-span-query-toggle";
        String panel = "[id='pk-span-query-" + spanId + "']";

        assertThat(panelOpen(panel)).as("closed until asked for").isFalse();

        overlay.click(queryToggle);

        assertThat(panelOpen(panel)).isTrue();
        assertThat(overlay.text(queryToggle)).matches("1 query(, [0-9.,]+ result rows?)?");
        assertThat(overlay.text(panel + " .pk-code-block").toLowerCase(Locale.ROOT))
                .contains("select");

        overlay.click(queryToggle);

        assertThat(panelOpen(panel)).isFalse();
    }

    /**
     * A query or logs toggle is the small expand button every surface shares (components.css's
     * .pk-btn--expand): a chevron follows its label and turns over while the panel is open.
     * The turn is a transition, so its end is what is waited for.
     */
    @Test
    void aPanelTogglesChevronTurnsOverWhileItsPanelIsOpen() {
        String chevron = "getComputedStyle(root.querySelector('.pk-span-query-toggle'), '::after')";
        openPersonsPage();
        awaitTrace(toolbar.traceId(), "trace => (trace.data.queries || []).length > 0");
        toolbar.openOverlay();
        overlay.waitFor(".pk-span-query-toggle");

        assertThat(overlay.evaluate("root => " + chevron + ".content")).isEqualTo("\"▾\"");
        assertThat(overlay.evaluate("root => " + chevron + ".transform")).isEqualTo("none");

        overlay.click(".pk-span-query-toggle");

        overlay.waitUntil("root => new DOMMatrix(" + chevron + ".transform).a < -0.99");

        overlay.click(".pk-span-query-toggle");

        overlay.waitUntil("root => " + chevron + ".transform === 'none'");
    }

    /**
     * A span event is drawn on that span's own track, named, so a reader spots an exception or
     * a checkpoint without opening anything. Written straight to the store: the sample app's
     * instrumentation records no events, and one that started to would not do it on request.
     */
    @Test
    void aSpanEventIsMarkedOnItsTrackWithItsName() {
        openTraceDeepLink(storeATraceWithASpanEvent());
        overlay.waitFor("#pk-gantt-rows");

        assertThat(overlay.evaluate("root => root.querySelector('.pk-gantt-event-marker').getAttribute('aria-label')"))
                .isEqualTo("Event: exception");
        assertThat(overlay.text(".pk-gantt-event-tooltip")).isEqualTo("exception");
    }

    /**
     * The tooltip that names an event shows for the keyboard as it does for the pointer. Tab
     * comes first, so the engine takes the focus that follows for keyboard focus.
     */
    @Test
    void anEventMarkersTooltipShowsOnKeyboardFocus() {
        String tooltipOpacity = "root => getComputedStyle(root.querySelector('.pk-gantt-event-tooltip')).opacity";
        openTraceDeepLink(storeATraceWithASpanEvent());
        overlay.waitFor(".pk-gantt-event-marker");
        assertThat(overlay.evaluate(tooltipOpacity)).isEqualTo("0");
        page.keyboard().press("Tab");

        overlay.evaluate("root => root.querySelector('.pk-gantt-event-marker').focus()");

        assertThat(overlay.evaluate("root => root.querySelector('.pk-gantt-event-marker').matches(':focus-visible')"))
                .isEqualTo(true);
        overlay.waitUntil("root => (" + tooltipOpacity + ")(root) === '1'");
    }

    /**
     * The listing row for an async subtree, and its link back to the enclosing
     * trace. /orders/enrich dispatches {@code EnrichmentService.enrich} on a task executor
     * with the testing app's context propagation on (see {@code AsyncTraceCaptureIT}, the
     * only other test that drives this endpoint), so the store ends up with one bundle
     * carrying both the request's own root span and the async entry span - and
     * {@code TraceInsightsService.rowsOf} lists the two as separate rows sharing one
     * trace id.
     */
    @Test
    void anAsyncRowLinksToItsEnclosingTraceAndOpensItsOwnSubtree() {
        String traceId = triggerOrderEnrichment();
        awaitTrace(traceId, ASYNC_SPAN_CAPTURED);

        openDashboard();
        dashboard.openTracesTab();
        dashboard.awaitListedTraceRowCount(traceId, 2);

        Locator asyncRow = page.locator(Dashboard.traceItem(traceId) + "[data-subtree-root-span-id]");
        String asyncSpanId = asyncRow.getAttribute("data-subtree-root-span-id");

        assertThat(asyncRow.locator(".pk-trace-item__icon").getAttribute("aria-label"))
                .as("the async row's icon carries root-actions.js's ASYNC_TASK label")
                .isEqualTo("Async Task");

        Locator enclosingLink = asyncRow.locator(".pk-trace-item__enclosing-link");
        assertThat(enclosingLink.getAttribute("aria-label"))
                .as("the link back names the enclosing trace, distinct from the SCHEDULED_JOB "
                        + "row's own scheduler link")
                .isEqualTo("View the trace this ran under");

        dashboard.openListedTrace(Dashboard.asyncTraceItem(traceId, asyncSpanId), traceId);

        assertThat(overlay.selectedTab()).isEqualTo("spans");
        assertThat(page.url())
                .as("the async row's open button lands on the Spans tab scoped to its own "
                        + "subtree, not the whole trace")
                .contains("#traces/" + traceId + "/spans?root=" + asyncSpanId);
    }

    /**
     * An async subtree renders collapsed by default - its own toggle starts
     * {@code aria-expanded="false"} with its descendants hidden - while a sibling
     * synchronous span stays visible, and the entry itself carries a visible "background"
     * marker. This one ends at 320ms, inside the trace's 1000ms window, so it stays on the
     * trace's scale: the entry sits 100ms in and is 50ms wide, its grandchild sits 120ms in
     * and is 200ms wide, and the grandchild's share reads 20% of the trace, with no marker
     * saying the scale changed. The grandchild ends well after its async parent's own
     * declared end (100+50=150ms vs 120+200=320ms), which is what the subtree's window is
     * measured from.
     */
    @Test
    void anAsyncSubtreeCollapsesByDefaultAndKeepsTheTraceScaleWhenItFits() {
        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const entry = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`).closest('.pk-gantt-span');
                const hidden = id => entry(id).style.display === 'none';
                const bar = id => entry(id).querySelector('.pk-gantt-bar');
                const pct = value => Number(parseFloat(value)).toFixed(1);
                return [
                    entry('a').querySelector('.pk-gantt-toggle').getAttribute('aria-expanded'),
                    hidden('g'),
                    hidden('s'),
                    entry('a').querySelector('.pk-span-async-chip')?.textContent ?? null,
                    entry('a').querySelector('.pk-span-async-chip')?.getAttribute('aria-hidden'),
                    entry('a').querySelector('.pk-gantt-name__toggle').getAttribute('aria-label'),
                    pct(bar('a').style.left), pct(bar('a').style.width),
                    pct(bar('g').style.left), pct(bar('g').style.width),
                    entry('g').querySelector('.pk-gantt-duration').textContent.split(' · ').slice(0, 2).join(' · '),
                    container.querySelectorAll('.pk-span-scale-chip').length
                ];
            })()
            """, asyncSubtreeTrace());

        @SuppressWarnings("unchecked")
        List<Object> subtreeFacts = (List<Object>) facts;
        assertThat(subtreeFacts)
                .containsExactly(
                        "false",
                        true,
                        false,
                        "background",
                        "true",
                        "async task, App code, background work",
                        "10.0",
                        "5.0",
                        "12.0",
                        "20.0",
                        "200ms · 20%",
                        0);
    }

    /**
     * On {@link #overflowingAsyncSubtreeTrace()} the subtree runs to 1220ms, past the trace's
     * 1000ms window, so its descendants are drawn on the subtree's own 900ms to 1220ms window
     * (320ms): the grandchild starts 20ms in (6.3%) and takes 300ms (93.8%), and its share reads
     * 94% of the async work. The row says so in visible text with a hover text, and the entry's
     * own bar and the synchronous root stay on the trace's scale and carry no such marker.
     */
    @Test
    void anAsyncSubtreeThatOutlivesTheTraceIsRescaledAndMarked() {
        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const entry = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`).closest('.pk-gantt-span');
                const bar = id => entry(id).querySelector('.pk-gantt-bar');
                const pct = value => Number(parseFloat(value)).toFixed(1);
                const chip = id => entry(id).querySelector('.pk-span-scale-chip');
                return [
                    pct(bar('a').style.left), pct(bar('a').style.width),
                    pct(bar('g').style.left), pct(bar('g').style.width),
                    entry('g').querySelector('.pk-gantt-duration').textContent.split(' · ').slice(0, 2).join(' · '),
                    chip('g')?.textContent ?? null,
                    chip('g')?.getAttribute('aria-hidden'),
                    chip('g')?.title.includes('async work') ?? false,
                    chip('a') === null,
                    chip('root') === null
                ];
            })()
            """, overflowingAsyncSubtreeTrace());

        @SuppressWarnings("unchecked")
        List<Object> subtreeFacts = (List<Object>) facts;
        assertThat(subtreeFacts)
                .containsExactly(
                        "90.0", "5.0", "6.3", "93.8", "300ms · 94%", "scaled to async work", null, true, true, true);
    }

    /**
     * A real async task, from {@code /orders/enrich?notify=true}: the request answers at once and
     * the task runs on past the trace's window, so the rows below the entry are drawn on its own
     * window and say so. The entry row stays on the trace's scale.
     */
    @Test
    void aRealAsyncTaskThatOutlivesItsRequestMarksTheRowsBelowItsEntry() {
        String traceId = traceIdOf(page.navigate(baseUrl + contextPath() + "/orders/enrich?notify=true"));
        awaitTrace(
                traceId,
                "trace => { const tasks = span => !span ? 0 : (span.name === 'async task' ? 1 : 0)"
                        + " + (span.children || []).reduce((n, c) => n + tasks(c), 0);"
                        + " return " + "(" + ROOT_SPAN_EXPORTED + ")(trace) && tasks(trace.data.rootSpan) >= 2; }");

        openTraceDeepLink(traceId);
        overlay.waitFor("#pk-gantt-rows");

        assertThat(overlay.evaluate("""
                        root => [...root.querySelectorAll('#pk-gantt-rows .pk-gantt-span')]
                            .map(entry => [entry.classList.contains('pk-gantt-span--async'),
                                entry.querySelector('.pk-gantt-row .pk-span-scale-chip') !== null])
                        """))
                .as("only the span below the async entry is marked: request root, handler, entry, child")
                .isEqualTo(List.of(
                        List.of(false, false), List.of(false, false), List.of(true, false), List.of(false, true)));
    }

    /**
     * The backend serves span starts as Java's Instant writes them, to the nanosecond. Every
     * engine must drop what lies past the millisecond, as the epoch longs did: WebKit's own
     * Date.parse rounds 0.250999999s up, which put the bar at 25.1%, not 25%.
     */
    @Test
    void readsNanosecondStartsToTheMillisecond() {
        Instant start = Instant.parse("2026-10-23T10:00:00.000123456Z");
        String toTheNanosecond = trace(span("root")
                        .startTime(start)
                        .durationMs(1000)
                        .children(span("a")
                                .startTime(Instant.parse("2026-10-23T10:00:00.250999999Z"))
                                .durationMs(500)))
                .startTime(start)
                .durationMs(1000)
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const bar = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`)
                    .closest('.pk-gantt-span').querySelector('.pk-gantt-bar');
                return [bar('root').style.left, bar('a').style.left, bar('a').style.width];
            })()
            """, toTheNanosecond);

        assertThat(facts).isEqualTo(List.of("0%", "25%", "50%"));
    }

    /**
     * On the fixture of {@link #anAsyncSubtreeCollapsesByDefaultAndKeepsTheTraceScaleWhenItFits}:
     * {@code ?root=<spanId>} scopes the tab to one subtree, on that subtree's own basis. Two
     * things this guards: the default-collapse pass must not collapse the very entry the
     * scoped view is rendering - skipped as the tab's own first entry - or the isolated view
     * would open on nothing; and the trace's other spans (the enclosing root and the sibling)
     * must not appear at all.
     */
    @Test
    void scopingToAnAsyncEntryRendersOnlyThatSubtreeExpanded() {
        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg), {filters: {root: 'a'}});
                const rows = [...container.querySelectorAll('.pk-gantt-row')].map(row => row.dataset.spanId);
                const gEntry = container.querySelector('.pk-gantt-row[data-span-id="g"]').closest('.pk-gantt-span');
                return [rows.join(','), container.querySelector('.pk-gantt-toggle').getAttribute('aria-expanded'), gEntry.style.display];
            })()
            """, asyncSubtreeTrace());

        @SuppressWarnings("unchecked")
        List<Object> scopedFacts = (List<Object>) facts;
        assertThat(scopedFacts).containsExactly("a,g", "true", "");
    }

    /**
     * On a real captured async subtree, from the endpoint
     * {@link #anAsyncRowLinksToItsEnclosingTraceAndOpensItsOwnSubtree} drives: the
     * {@code ?root=<spanId>} deep link the async row's own open button lands
     * on scopes the Spans tab to that span alone - its enclosing request root and
     * spring.handler are excluded - and it carries the "background" marker end to end from
     * the real backend. Then pins {@code url-state.js}'s documented rule rather than
     * fighting it (see spans.js's own module doc): switching tabs scopes params to the tab
     * that restored them, so a round trip through another tab must widen the Spans tab back
     * to the full tree, and the param must leave the URL with it.
     */
    @Test
    void deepLinkedRootParamScopesTheSpansTabAndIsClearedByATabRoundTrip() {
        String traceId = triggerOrderEnrichment();
        awaitTrace(traceId, ASYNC_SPAN_CAPTURED);

        openDashboard();
        dashboard.openTracesTab();
        dashboard.awaitListedTraceRowCount(traceId, 2);
        Locator asyncRow = page.locator(Dashboard.traceItem(traceId) + "[data-subtree-root-span-id]");
        String asyncSpanId = asyncRow.getAttribute("data-subtree-root-span-id");

        dashboard.openListedTrace(Dashboard.asyncTraceItem(traceId, asyncSpanId), traceId);
        overlay.waitFor("#pk-gantt-rows");

        assertThat(page.url())
                .as("the async row's own open button lands here")
                .contains("#traces/" + traceId + "/spans?root=" + asyncSpanId);
        assertThat(renderedGanttRows())
                .as("scoped to the async entry alone; its enclosing request root and spring.handler are excluded")
                .isEqualTo(1);
        assertThat((String)
                        overlay.evaluate("root => root.querySelector('#pk-gantt-rows .pk-gantt-row').dataset.spanId"))
                .isEqualTo(asyncSpanId);
        assertThat((String) overlay.evaluate("root => root.querySelector('.pk-span-async-chip')?.textContent ?? null"))
                .as("the real backend's asyncEntry flag reaches the rendered chip")
                .isEqualTo("background");

        overlay.openTab("queries");
        overlay.openTab("spans");
        overlay.waitFor("#pk-gantt-rows");

        assertThat(renderedGanttRows())
                .as("a tab round-trip clears the tab's own params, widening back to the full tree")
                .isGreaterThan(1);
        assertThat(page.url()).as("the param is gone from the URL too").doesNotContain("root=");
    }

    /** Only what the summary names is listed, nothing at all without hotspots, and a click jumps through the overlay. */
    @Test
    void theHotspotListShowsWhatTheSummaryNamesAndJumpsThroughTheOverlay() {
        String withAHotspot = trace(span("a"))
                .hotspots(new TraceSummary.Hotspot("a", "a", "a", null, 7))
                .json();
        String withoutHotspots = trace(span("a")).json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const jumps = [];
                const rendered = trace => {
                    const container = document.createElement('div');
                    m.render(container, JSON.parse(trace), {goToSpan: spanId => jumps.push(spanId)});
                    return container;
                };
                const listed = rendered(arg[0]);
                listed.querySelector('.pk-gantt-hotspot').click();
                return {
                    empty: rendered(arg[1]).querySelector('.pk-gantt-hotspots') === null,
                    text: listed.querySelector('.pk-gantt-hotspot').textContent,
                    jumps
                };
            })()
            """, List.of(withAHotspot, withoutHotspots));

        assertThat(facts).isEqualTo(Map.of("empty", true, "text", "a7ms", "jumps", List.of("a")));
    }

    /** The row reads the server's label, so a call recorded as {@code http post} reads {@code http POST}, and its hotspot and tooltip do too. */
    @Test
    void anOutgoingCallRowReadsHttpPostUpperCase() {
        String payload = trace(span("a")
                        .name("http post")
                        .label("http POST")
                        .kind(Span.Kind.CLIENT)
                        .callType(CallType.OUTGOING)
                        .selfMs(40))
                .hotspots(new TraceSummary.Hotspot("a", "http post", "http POST", null, 40))
                .json();

        Object texts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg), {goToSpan: () => {}});
                const text = selector => container.querySelector(selector).textContent;
                return [text('.pk-gantt-name__text'), text('.pk-gantt-hotspot__name'),
                    container.querySelector('.pk-gantt-name__toggle').title];
            })()
            """, payload);

        assertThat(texts).isEqualTo(List.of("http POST", "http POST", "http POST"));
    }

    /** SLOW and VERY_SLOW judge a span's self time, so a span whose children covered part of its time shows it. */
    @Test
    void theDurationNamesTheSelfTimeOfASpanItsChildrenCovered() {
        assertThat(importModule("trace-detail/tabs/spans.js", """
                    [m.durationText({durationMs: 300, selfMs: 300}, 600),
                     m.durationText({durationMs: 300, selfMs: 120}, 600),
                     m.durationText({durationMs: 300}, 600)]
                    """))
                .isEqualTo(List.of("300ms · 50%", "300ms · 50% · self 120ms", "300ms · 50%"));
    }

    /** From a second up a duration is a decimal figure: the axis, a row's duration and self time, a hotspot. */
    @Test
    void theSpansTabWritesItsDurationsInTheDashboardLocale() {
        String slowRequest = trace(span("a")
                        .durationMs(1500)
                        .selfMs(1250)
                        .children(span("b").durationMs(250).selfMs(250)))
                .durationMs(1500)
                .hotspots(new TraceSummary.Hotspot("a", "a", "a", null, 1250))
                .json();

        Object texts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg), {locale: 'de-DE', goToSpan: () => {}});
                const textsOf = selector => Array.from(container.querySelectorAll(selector), el => el.textContent);
                return {
                    ticks: textsOf('.pk-gantt-header__timeline span'),
                    durations: textsOf('.pk-gantt-duration'),
                    hotspots: textsOf('.pk-gantt-hotspot__self')
                };
            })()
            """, slowRequest);

        assertThat(texts)
                .isEqualTo(Map.of(
                        "ticks", List.of("0s", "0,38s", "0,75s", "1,13s", "1,50s"),
                        "durations", List.of("1,50s · 100% · self 1,25s", "250ms · 17%"),
                        "hotspots", List.of("1,25s")));
    }

    /**
     * A duration colour carries only issues in milliseconds, so every other issue gets a badge on
     * its row, a type the frontend has never heard of included. A type gets one badge, titled with
     * each of its issues and coloured by the worst of them. The details list every issue.
     */
    @Test
    void issueBadgesMarkWhatNoDurationColourCarries() {
        String sixIssues = trace(span("a")
                        .issues(
                                issue(IssueType.SLOW, IssueSeverity.WARNING, IssueUnit.MS, "slow"),
                                repeatedQuery("repeated"),
                                issue(IssueType.CLIENT_ERROR, IssueSeverity.WARNING, IssueUnit.STATUS, "invented"),
                                repeatedQuery("repeated again"),
                                issue(IssueType.CLIENT_ERROR, IssueSeverity.ERROR, IssueUnit.STATUS, "invented worse"),
                                issue(
                                        IssueType.CLIENT_ERROR,
                                        IssueSeverity.WARNING,
                                        IssueUnit.STATUS,
                                        "invented again")))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                const trace = JSON.parse(arg);
                // no record can hold a type and a unit the backend has yet to invent
                trace.data.rootSpan.issues.filter(issue => issue.type === 'CLIENT_ERROR')
                    .forEach(issue => Object.assign(issue, {type: 'NOT_YET_INVENTED', unit: 'rows'}));
                m.render(container, trace);
                container.querySelector('.pk-gantt-name__toggle').click();
                return {
                    badges: [...container.querySelectorAll('.pk-gantt-name .pk-badge')]
                        .map(badge => badge.textContent + '|' + badge.className + '|' + badge.title),
                    messages: [...container.querySelectorAll('.pk-span-issues__message')].map(message => message.textContent)
                };
            })()
            """, sixIssues);

        assertThat(facts)
                .isEqualTo(Map.of(
                        "badges",
                        List.of(
                                "REPEATED QUERY|pk-badge pk-badge--warn|repeated\nrepeated again",
                                "NOT YET INVENTED|pk-badge pk-badge--error|invented\ninvented worse\ninvented again"),
                        "messages",
                        List.of("slow", "repeated", "invented", "repeated again", "invented worse", "invented again")));
    }

    private static final String HELD_MESSAGE =
            "This connection of orders-db was held for 883 ms and unused for 814 ms at a stretch, during http post."
                    + " No other request could use it.";

    private static TracePayloads.SpanPayload heldConnection(String spanId, List<String> callSpanIds) {
        return span(spanId)
                .name("connection")
                .kind(Span.Kind.CLIENT)
                .tag("jdbc.datasource.name", "orders-db")
                .durationMs(883)
                .selfMs(883)
                .issues(new ConnectionHeldIssue(
                        IssueType.CONNECTION_HELD,
                        IssueSeverity.WARNING,
                        spanId,
                        814,
                        100,
                        IssueUnit.MS,
                        HELD_MESSAGE,
                        "orders-db",
                        883,
                        814,
                        callSpanIds));
    }

    /** A held connection says how long it sat unused, not how long it took, so it is badged and its duration keeps its calm colour. */
    @Test
    void aHeldConnectionGetsABadgeAndKeepsItsDuration() {
        String held = trace(heldConnection("a", List.of())).durationMs(883).json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                return {
                    badges: [...container.querySelectorAll('.pk-gantt-name .pk-badge')]
                        .map(badge => badge.textContent + '|' + badge.className + '|' + badge.title),
                    duration: container.querySelector('.pk-gantt-duration').className
                };
            })()
            """, held);

        assertThat(facts)
                .isEqualTo(Map.of(
                        "badges",
                        List.of("CONNECTION HELD|pk-badge pk-badge--warn|" + HELD_MESSAGE),
                        "duration",
                        "pk-gantt-duration"));
    }

    /** The pool the connection row used to append to its name now arrives as the span's target. */
    @Test
    void theConnectionRowNoLongerAppendsItsPool() {
        String pooled = trace(span("root")
                        .children(
                                heldConnection("a", List.of()).target("orders-db"),
                                span("b").name("handler")))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                const toggle = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"] .pk-gantt-name__toggle`);
                const part = (id, kind) => toggle(id).querySelector(`.pk-gantt-name__${kind}`)?.textContent ?? null;
                return {
                    connection: part('a', 'label') + '|' + part('a', 'target'),
                    connectionLabel: toggle('a').getAttribute('aria-label'),
                    connectionTitle: toggle('a').title,
                    other: part('b', 'label') + '|' + part('b', 'target') + '|' + toggle('b').getAttribute('aria-label')
                };
            })()
            """, pooled);

        assertThat(facts)
                .isEqualTo(Map.of(
                        "connection", "connection|orders-db",
                        "connectionLabel", "connection, orders-db, App code",
                        "connectionTitle", "connection, orders-db",
                        "other", "handler|null|handler, App code"));
    }

    private static List<SpanData> connectionTo(String traceId, String pool) {
        return List.of(
                TraceShapes.httpRoot(traceId, "/orders").at(0, 100).build(),
                TestSpans.span(traceId, "connection")
                        .parent("root")
                        .named("connection")
                        .kind(Span.Kind.CLIENT)
                        .tag("jdbc.datasource.name", pool)
                        .tag("jdbc.datasource.pool", pool)
                        .at(5, 50)
                        .build());
    }

    /** A stored trace whose connection row calls {@code pool}: the server names it as the row's target. */
    private String storeConnectionTo(String pool) {
        return stored(id -> connectionTo(id, pool));
    }

    /**
     * As {@link #storeConnectionTo}, through the capture path the application's own spans take. The run's
     * counters then see the pool, so the server names it, whatever its length, and the app declares no such pool.
     */
    private String captureConnectionTo(String pool) {
        String traceId = TestSpans.newTraceId();
        connectionTo(traceId, pool).forEach(span -> capture.publishEvent(new SpanDataEvent(span)));
        return traceId;
    }

    /** What the connection row's target paints: its colour and whether it sits whole inside the name text. */
    private Map<?, ?> targetFacts(String traceId) {
        openTraceDeepLinkToMeasure(traceId, ".pk-gantt-row[data-span-id='connection'] .pk-gantt-name__label");
        return (Map<?, ?>) overlay.evaluate("""
                root => {
                    const row = root.querySelector(".pk-gantt-row[data-span-id='connection']");
                    const text = row.querySelector('.pk-gantt-name__text').getBoundingClientRect();
                    const target = row.querySelector('.pk-gantt-name__target');
                    const box = target.getBoundingClientRect();
                    const probe = document.createElement('span');
                    probe.style.color = 'var(--pk-text-muted)';
                    root.append(probe);
                    const muted = getComputedStyle(probe).color;
                    probe.remove();
                    return {
                        color: getComputedStyle(target).color,
                        muted,
                        whole: box.top >= text.top - 0.5 && box.bottom <= text.bottom + 0.5
                            && box.left >= text.left - 0.5 && box.right <= text.right + 0.5,
                        offLine: box.top >= text.bottom - 0.5
                    };
                }
                """);
    }

    private void assertTargetFitsAndIsMuted() {
        page.setViewportSize(1280, 800);
        Map<?, ?> facts = targetFacts(storeConnectionTo("orders-db"));

        assertThat(facts.get("whole"))
                .as("the target sits inside the name text")
                .isEqualTo(true);
        assertThat(facts.get("color")).as("the target's colour").isEqualTo(facts.get("muted"));
    }

    private void assertTargetWrapsOutOfSight() {
        page.setViewportSize(375, 667);
        String traceId = captureConnectionTo("orders-db-" + "replica-".repeat(10) + "eu");
        Map<?, ?> facts = targetFacts(traceId);

        assertThat(facts.get("offLine"))
                .as("the target wraps wholly below the one visible line, never clipped mid-text")
                .isEqualTo(true);
        assertThat(facts.get("whole")).isEqualTo(false);
        assertThat((Boolean) overlay.evaluate("""
                        root => {
                            const label = root.querySelector(".pk-gantt-row[data-span-id='connection'] .pk-gantt-name__label");
                            return label.textContent === 'connection' && label.scrollWidth <= label.clientWidth;
                        }
                        """))
                .as("the label still paints whole beside the hidden target")
                .isTrue();
    }

    @Test
    void aTargetThatFitsShowsMutedBesideTheLabel() {
        assertTargetFitsAndIsMuted();
    }

    @Test
    void aTargetThatDoesNotFitIsHiddenWhole() {
        assertTargetWrapsOutOfSight();
    }

    /** The muted target and the hidden one are both read against the active theme's tokens. */
    @Test
    void theTargetRuleHoldsInLightAndDark() {
        for (ColorScheme scheme : List.of(ColorScheme.LIGHT, ColorScheme.DARK)) {
            emulateOsColorScheme(scheme);
            assertTargetFitsAndIsMuted();
            assertTargetWrapsOutOfSight();
        }
    }

    /** The details of a held connection link the calls that ran while it sat unused, each to its own row. */
    @Test
    void theHeldConnectionDetailsLinkItsCalls() {
        String heldAt = stored(id -> List.of(
                TraceShapes.httpRoot(id, "/orders").at(0, 1000).build(),
                TestSpans.span(id, "connection")
                        .parent("root")
                        .named("connection")
                        .kind(Span.Kind.CLIENT)
                        .tag("jdbc.datasource.name", "orders-db")
                        .tag("jdbc.datasource.pool", "orders-db")
                        .event("acquired", 5)
                        .at(5, 895)
                        .build(),
                TestSpans.span(id, "call")
                        .parent("root")
                        .named("http post")
                        .kind(Span.Kind.CLIENT)
                        .at(100, 700)
                        .build()));
        openTraceDeepLink(heldAt);
        overlay.waitFor("#pk-gantt-rows");

        overlay.click(".pk-gantt-row[data-span-id='connection'] .pk-gantt-name__toggle");
        overlay.waitFor("#pk-span-attrs-connection .pk-span-issues .pk-span-tree-link");
        Object links = overlay.evaluate("root => [...root.querySelectorAll("
                + "'#pk-span-attrs-connection .pk-span-issues .pk-span-tree-link')]"
                + ".map(link => link.dataset.spanId + '|' + link.getAttribute('aria-label'))");
        overlay.click("#pk-span-attrs-connection .pk-span-issues .pk-span-tree-link");

        assertThat(links).isEqualTo(List.of("call|Show http post in the span tree"));
        assertThat(awaitJumpLanding()).containsEntry("flashed", "call").containsEntry("focused", "call");
    }

    /** A validation failure is the visitor's mistake handled, so its badge takes the calm info tier, below a warning beside it. */
    @Test
    void aValidationFailureBadgeIsCalm() {
        String twoIssues = trace(span("a")
                        .issues(
                                issue(IssueType.VALIDATION_FAILED, IssueSeverity.INFO, IssueUnit.ERRORS, "invalid"),
                                repeatedQuery("repeated")))
                .json();

        Object badges = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                return [...container.querySelectorAll('.pk-gantt-name .pk-badge')]
                    .map(badge => badge.textContent + '|' + badge.className + '|' + badge.title);
            })()
            """, twoIssues);

        assertThat(badges)
                .isEqualTo(List.of(
                        "VALIDATION FAILED|pk-badge pk-badge--info|invalid",
                        "REPEATED QUERY|pk-badge pk-badge--warn|repeated"));
    }

    /**
     * The details panel keeps what the server worked out apart from what the span recorded, under
     * a heading each: the call type, its target and the issues in one, the kind, id, exception and
     * tags in the other. The statement stays in the query panel.
     */
    @Test
    void theDetailsPanelSeparatesPeekabootsReadingFromWhatWasRecorded() {
        HttpTarget target = new HttpTarget(
                Attributed.fromSpan("GET"),
                Attributed.fromSpan("http://localhost:8081"),
                Attributed.fromSpan("/anything/profiles/7"),
                Attributed.fromSpan(List.of(new HttpTarget.Parameter("email", "******@example.com"))));
        String payload = trace(span("a")
                        .name("GET /people")
                        .kind(Span.Kind.SERVER)
                        .callType(CallType.INCOMING)
                        .children(
                                span("b")
                                        .name("http get")
                                        .kind(Span.Kind.CLIENT)
                                        .callType(CallType.OUTGOING)
                                        .call(target)
                                        .status(SpanStatus.ERROR)
                                        .exception(new SpanExceptionInfo(
                                                "java.io.IOException", "reset", null, List.of(), List.of()))
                                        .tag("http.url", "http://localhost:8081/anything/profiles/7?email=a")
                                        .issues(issue(
                                                IssueType.SLOW, IssueSeverity.WARNING, IssueUnit.MS, "took 900ms")),
                                span("c")
                                        .name("SELECT person")
                                        .kind(Span.Kind.CLIENT)
                                        .callType(CallType.SQL)
                                        .statement(statement("select 1"))))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                container.querySelector('.pk-gantt-all-details').click();
                const panel = id => container.querySelector(`.pk-gantt-row[data-span-id="${id}"]`).closest('.pk-gantt-span')
                    .querySelector('.pk-span-panel--attrs');
                const [reading, recorded] = panel('b').querySelectorAll(':scope > section');
                const texts = (section, selector) => Array.from(section.querySelectorAll(selector)).map(el => el.textContent);
                const heading = section => section.querySelector('h3');
                const labelled = section => section.getAttribute('aria-labelledby') === heading(section).id;
                const has = (section, selector) => section.querySelector(selector) !== null;
                return [
                    panel('b').querySelectorAll(':scope > section').length,
                    texts(panel('b'), 'h3').join(' | '),
                    labelled(reading) && labelled(recorded),
                    texts(reading, '.pk-span-details__type').concat(texts(reading, '.pk-span-details__method')).join(' / '),
                    texts(reading, '.pk-call-target__label').join(),
                    texts(reading, '.pk-call-target__part').join(' | '),
                    texts(reading, '.pk-span-issues__message').join(),
                    ['.pk-span-details__kind', '.pk-copy', '.pk-span-details__exception', '.pk-span-tags'].map(sel => has(reading, sel)).join(),
                    texts(recorded, '.pk-span-details__kind').join(),
                    ['.pk-copy', '.pk-span-details__exception', '.pk-span-tags__key'].map(sel => has(recorded, sel)).join(),
                    ['.pk-span-details__type', '.pk-call-target', '.pk-span-issues'].map(sel => has(recorded, sel)).join(),
                    has(panel('c'), '.pk-code-block')
                ];
            })()
            """, payload);

        @SuppressWarnings("unchecked")
        List<Object> panelFacts = (List<Object>) facts;
        assertThat(panelFacts)
                .containsExactly(
                        2,
                        "Peekaboot's reading | Recorded on the span",
                        true,
                        "Outgoing call / GET",
                        "Base URL,Path,Query",
                        "http://localhost:8081 | /anything/profiles/7 | email = ******@example.com",
                        "took 900ms",
                        "false,false,false,false",
                        "Client span",
                        "true,true,true",
                        "false,false,false",
                        false);
    }

    /** Nothing was derived for application code but its type, so the reading has no target rows. */
    @Test
    void anAppCodeSpanShowsOnlyItsTypeAndIssues() {
        String payload = trace(span("a")
                        .name("PersonService.find")
                        .callType(CallType.APP_CODE)
                        .issues(issue(IssueType.SLOW, IssueSeverity.WARNING, IssueUnit.MS, "took 900ms")))
                .json();

        Object facts = importModule("trace-detail/tabs/spans.js", """
            (() => {
                const container = document.createElement('div');
                m.render(container, JSON.parse(arg));
                container.querySelector('.pk-gantt-all-details').click();
                const reading = container.querySelector('.pk-span-panel--attrs > section');
                return [
                    reading.querySelector('.pk-span-details__type').textContent,
                    reading.querySelector('.pk-call-target') === null,
                    Array.from(reading.querySelectorAll('.pk-span-issues__message')).map(el => el.textContent).join()
                ];
            })()
            """, payload);

        @SuppressWarnings("unchecked")
        List<Object> appCodeFacts = (List<Object>) facts;
        assertThat(appCodeFacts).containsExactly("App code", true, "took 900ms");
    }

    /** The panel's longest values wrap or break inside a phone-sized viewport instead of pushing the page sideways. */
    @Test
    void thePanelStaysWithinANarrowViewport() {
        String url = "http://localhost:8081/anything/" + "segment/".repeat(20) + "?email=" + "x".repeat(150);
        String traceId = stored(id -> List.of(
                TraceShapes.httpRoot(id, "/long").at(0, 20).build(),
                TestSpans.span(id, "call")
                        .parent("root")
                        .named("http get")
                        .kind(Span.Kind.CLIENT)
                        .at(1, 10)
                        .tag("http.url", url)
                        .tag("method", "GET")
                        .build()));
        page.setViewportSize(375, 667);
        openTraceDeepLink(traceId);
        overlay.waitFor(".pk-gantt-all-details");
        overlay.click(".pk-gantt-all-details");

        overlay.waitFor(".pk-call-target__part");
        assertThat((Boolean) overlay.evaluate("""
                        root => {
                            const panel = root.querySelector('.pk-gantt-row[data-span-id="call"]').closest('.pk-gantt-span')
                                .querySelector('.pk-span-panel--attrs');
                            const part = panel.querySelector('.pk-call-target__part');
                            return panel.scrollWidth <= panel.clientWidth && part.getBoundingClientRect().right <= 375.5
                                && document.scrollingElement.scrollWidth <= 375;
                        }"""))
                .as("the panel and its longest value stay inside the viewport")
                .isTrue();
    }

    private String storeATraceWithASpanEvent() {
        String traceId = TestSpans.newTraceId();
        traceStore.addSpan(TraceShapes.httpRoot(traceId, "/events-fixture")
                .at(0, 40)
                .event("exception", 20)
                .build());
        return traceId;
    }
}
