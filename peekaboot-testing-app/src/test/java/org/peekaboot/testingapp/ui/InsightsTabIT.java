package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.WaitForSelectorState;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InsightsTabIT extends PlaywrightTestBase {

    private static final String CPU_PANEL = "#insights-panels .pk-insight-panel[data-panel-id='cpu']";

    /** The vendored chart library, which shared/uplot.js adds to the page for the first chart. */
    private static final String UPLOT_SCRIPT = "**/vendor/uplot/uplot.iife.min.js";

    @BeforeEach
    void captureBrowserConsole() {
        captureBrowserSignals();
    }

    private void openInsights() {
        openDashboard();
        dashboard.openTab("insights");
    }

    /** Collects every EventSource the page opens from here on in {@code window.__pkStreams}, in the order opened. */
    private void recordEventSources() {
        page.addInitScript("window.__pkStreams = [];"
                + "window.EventSource = class extends EventSource {"
                + "  constructor(...args) { super(...args); window.__pkStreams.push(this); }"
                + "};");
    }

    private int eventSourcesOpened() {
        return (int) page.evaluate("() => window.__pkStreams.length");
    }

    /**
     * Waits for a tick pushed after {@code previous} was read off {@code readout}. The changed
     * value and the blink have to be observed together: .pk-blink is only added for a value
     * that actually changed, but it outlives its animation, so finding it on its own says
     * nothing about any tick after the read. The test profile ticks every 250ms; the budget
     * is deliberately generous, since what is under test is that a pushed tick reaches the
     * DOM, not how fast a loaded CI host gets it there. CPU usage is re-sampled on every
     * tick, so its readout does move.
     */
    private void waitForAPushedTick(String readout, String previous) {
        page.waitForFunction(
                "([selector, previous]) => {"
                        + "  const element = document.querySelector(selector);"
                        + "  return !!element && element.textContent !== previous"
                        + "      && element.classList.contains('pk-blink');"
                        + "}",
                List.of(readout, previous),
                new Page.WaitForFunctionOptions().setTimeout(15000));
    }

    /**
     * A left-to-right drag across the middle of a chart's plotting area - uPlot's
     * drag-select gesture. Takes {@code [panelSelector, release]}: without the release the
     * button stays down, and the selection stays drawn.
     *
     * <p>Dispatched rather than driven through {@code page.mouse()}: uPlot ignores a
     * mousemove that reports no movement at all while a drag is in progress (its guard
     * against phantom moves), and Playwright's WebKit engine synthesizes every move with
     * movementX/movementY of 0, so a real-mouse drag selects nothing there. The release goes
     * to the document, which is where uPlot listens for it once a drag has started.
     *
     * <p>Targets .u-over (uPlot's own pointer-event-receiving overlay), not the canvas: the
     * canvas's left edge sits under the y-axis label gutter (~60px), which would skew the
     * selected window if used as the drag's origin. {@code dist} on cursor.drag defaults to
     * 0, so any non-zero width selects.
     */
    private static final String DRAG_SELECT = """
            ([panelSelector, release]) => {
                const over = document.querySelector(panelSelector + ' .u-over');
                const box = over.getBoundingClientRect();
                const y = box.top + box.height / 2;
                const from = box.left + box.width * 0.25;
                const to = box.left + box.width * 0.75;
                const steps = 10;
                const step = (to - from) / steps;
                const fire = (target, type, x, movementX, buttons) => target.dispatchEvent(new MouseEvent(type, {
                    bubbles: true, cancelable: true, view: window,
                    clientX: x, clientY: y, button: 0, buttons, movementX, movementY: 0
                }));
                fire(over, 'mousedown', from, 0, 1);
                for (let i = 1; i <= steps; i++) {
                    fire(over, 'mousemove', from + step * i, step, 1);
                }
                if (release) fire(document, 'mouseup', to, 0, 0);
            }
            """;

    private void dragZoomOnChart(String panelSelector) {
        page.evaluate(DRAG_SELECT, List.of(panelSelector, true));
    }

    /**
     * Opens Insights in {@code theme}, drags across the CPU chart without letting go, and
     * returns what the selection is drawn with: the width and colour of its left and of its
     * right edge, then its fill.
     */
    @SuppressWarnings("unchecked")
    private List<String> dragSelectionStyleIn(String theme) {
        setStoredTheme(theme);
        openInsights();
        page.waitForSelector(CPU_PANEL + " canvas");
        assertThat(page.getAttribute("html", "data-theme")).isEqualTo(theme);

        page.evaluate(DRAG_SELECT, List.of(CPU_PANEL, false));

        Locator selection = page.locator(CPU_PANEL + " .u-select");
        assertThat(selection.boundingBox().width)
                .as("the drag has selected a stretch of the plot")
                .isGreaterThan(page.locator(CPU_PANEL + " .u-over").boundingBox().width / 4);
        return (List<String>) selection.evaluate("""
            selection => {
                const style = getComputedStyle(selection);
                return [style.borderLeftWidth, style.borderLeftColor,
                    style.borderRightWidth, style.borderRightColor, style.backgroundColor];
            }
            """);
    }

    /** The width of the x window a panel is charting, off its own setScale readback. */
    private double chartedSpan(String panelSelector) {
        return Double.parseDouble(page.getAttribute(panelSelector, "data-zoom-max"))
                - Double.parseDouble(page.getAttribute(panelSelector, "data-zoom-min"));
    }

    /**
     * Waits until the panel charts a window materially narrower than {@code previousSpan}.
     *
     * <p>The narrowing is what proves a drag zoomed. Every chart auto-ranges its x scale on
     * construction and again on every live tick, so data-zoom-min/-max (see
     * insights-chart.js's setScale hook) is never absent, and once the level's ring is full
     * the window's left edge moves on its own with every tick: a wait on "that value
     * changed" is satisfied by a tick that zoomed nothing. An auto-range never narrows the
     * window, and the gesture selects the middle half of the plot, so a drag roughly halves
     * it.
     */
    private void waitForZoomIn(String panelSelector, double previousSpan) {
        page.waitForFunction(
                "([sel, previous]) => { const el = document.querySelector(sel); if (!el) return false;"
                        + " const span = Number(el.dataset.zoomMax) - Number(el.dataset.zoomMin);"
                        + " return span > 0 && span < previous * 0.8; }",
                List.of(panelSelector, previousSpan),
                new Page.WaitForFunctionOptions().setTimeout(30000));
    }

    /** Waits until the panel's window has widened back out well past {@code zoomedSpan} - a reset. */
    private void waitForZoomOut(String panelSelector, double zoomedSpan) {
        waitForZoomOut(panelSelector, zoomedSpan, 30000);
    }

    private void waitForZoomOut(String panelSelector, double zoomedSpan, int timeoutMs) {
        page.waitForFunction(
                "([sel, zoomed]) => { const el = document.querySelector(sel); if (!el) return false;"
                        + " return Number(el.dataset.zoomMax) - Number(el.dataset.zoomMin) > zoomed * 1.5; }",
                List.of(panelSelector, zoomedSpan),
                new Page.WaitForFunctionOptions().setTimeout(timeoutMs));
    }

    private String outlineWidth(String selector) {
        return (String) page.evaluate("(sel) => getComputedStyle(document.querySelector(sel)).outlineWidth", selector);
    }

    @Test
    void insightsTabIsAvailableAndOrdersPanelsByConfig() {
        openInsights();

        Object panelIds = page.evaluate("() => [...document.querySelectorAll('#insights-panels .pk-insight-panel')]"
                + ".map(el => el.dataset.panelId)");
        @SuppressWarnings("unchecked")
        List<String> ids = (List<String>) panelIds;

        // must exactly match the server config order - first four suffice as a strong signal
        assertThat(ids).startsWith("cpu", "load", "heap", "nonheap");
        // shipped but enabled: false in the bundled panels - a default that has to survive
        // the merge with this app's own panel file
        assertThat(ids).doesNotContain("thread-states");
    }

    @Test
    void levelSwitchOffersOneButtonPerConfiguredLevel() {
        openInsights();

        Object labels = page.evaluate("() => [...document.querySelectorAll('#insights-level .pk-insight-level')]"
                + ".map(el => el.textContent.trim())");
        @SuppressWarnings("unchecked")
        List<String> intervals = (List<String>) labels;

        // the test profile's own levels (application-test.yml): 250ms / 1500ms / 9s
        assertThat(intervals).containsExactly("250ms", "1.5s", "9s");
        // radio-like: exactly one segment is pressed, and it is the first configured level
        assertThat(page.locator("#insights-level .pk-insight-level[aria-pressed='true']")
                        .count())
                .isEqualTo(1);
        assertThat(page.getAttribute("#insights-level .pk-insight-level[data-level='0']", "aria-pressed"))
                .isEqualTo("true");
    }

    /**
     * Deep-linking straight to "#insights" renders the tab on the first cycle, and the
     * Overview tile row, which reads the same /api/insights/config, fills the moment
     * Overview is switched to - never before (see OverviewTabIT's
     * overviewSkipsTheTileFetchWhileAnotherTabIsShowing). The two readers de-duplicate
     * independently (each passes its own dedupeKey, see shared/api.js), so a switch to
     * Overview while this tab's own config request is still in flight leaves neither
     * holding the null: the tab's request is parked until the tile row has asked too.
     *
     * <p>Every wait is deliberately shorter than the 30s auto-refresh: something that
     * only appears once the next refresh cycle rebuilds it has still failed this. The
     * tab's own controls are asserted ATTACHED rather than visible - by then the Insights
     * panel is the hidden one.
     */
    @Test
    void deepLinkingStraightToInsightsRendersTheTabAndTheOverviewTiles() {
        ParkedRequest tabRequest = parkFirst("**/api/insights/config");
        page.navigate(dashboardUrl("#insights"));
        page.waitForSelector("#insights-tab.active");
        tabRequest.awaitParked();

        dashboard.openTab("overview");
        page.waitForSelector(
                "#insights-tiles .pk-insight-tile[data-tile-id='uptime']",
                new Page.WaitForSelectorOptions().setTimeout(10000));
        assertThat(page.locator("#insights-tiles .pk-insight-tile").count()).isEqualTo(4);
        assertThat(page.locator("#insights-tiles.hidden").count())
                .as("the tile row is populated, not left hidden")
                .isZero();

        tabRequest.resume();
        Page.WaitForSelectorOptions attached = new Page.WaitForSelectorOptions()
                .setState(WaitForSelectorState.ATTACHED)
                .setTimeout(10000);
        page.waitForSelector("#insights-level .pk-insight-level", attached);
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu']", attached);
        assertThat(page.locator("#insights-level .pk-insight-level").count()).isEqualTo(3);
    }

    @Test
    void legendMarkersAreSolidSwatchesNotOutlines() {
        openInsights();
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu'] .u-legend .u-marker");

        String background =
                (String) page.locator("#insights-panels .pk-insight-panel[data-panel-id='cpu'] .u-legend .u-marker")
                        .first()
                        .evaluate("el => getComputedStyle(el).backgroundColor");
        // an outline-only marker computes to fully transparent; a solid swatch must not
        assertThat(background).isNotEqualTo("rgba(0, 0, 0, 0)").isNotEqualTo("transparent");
    }

    @Test
    void chartsRenderOnlyInViewportAndLazilyBelowFold() {
        page.setViewportSize(1000, 600);
        openInsights();
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu'] canvas");

        // the last panel starts below the fold in this viewport -> no chart instantiated yet
        String lastPanel = "#insights-panels .pk-insight-panel[data-panel-id='log-events']";
        assertThat(page.locator(lastPanel + " canvas").count()).isZero();

        page.locator(lastPanel).scrollIntoViewIfNeeded();
        page.waitForSelector(lastPanel + " canvas");
    }

    /**
     * A panel whose meter this app does not have (insights-test-panels.yml adds one on
     * purpose) says so, instead of drawing axes and a legend over nothing but nulls.
     */
    @Test
    void panelWithoutAnyDataSaysSoInsteadOfCharting() {
        openInsights();
        String absent = "#insights-panels .pk-insight-panel[data-panel-id='absent-subsystem']";
        page.locator(absent).scrollIntoViewIfNeeded();

        page.waitForSelector(absent + ".pk-insight-panel--empty .pk-insight-empty");
        assertThat(page.textContent(absent + " .pk-insight-empty")).isEqualTo("No data");
        assertThat(page.locator(absent + " canvas").count()).isZero();

        // ...while the panels whose meters do exist are charted as usual
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu'] canvas");
    }

    @Test
    void tickPushBlinksPanelReadout() {
        openInsights();
        String value = "#insights-panels .pk-insight-panel[data-panel-id='cpu'] .pk-insight-current";
        page.waitForFunction("(selector) => document.querySelector(selector)?.textContent.trim()", value);
        String before = page.textContent(value);

        waitForAPushedTick(value, before);

        assertThat(page.textContent(value)).as("a live CPU reading moves").isNotEqualTo(before);
    }

    @Test
    void switchingGlobalLevelRefetchesDataAndRebuildsCharts() {
        openInsights();
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu'] canvas");

        Request request = page.waitForRequest(
                "**/api/insights/data?level=1&view=full",
                () -> page.click("#insights-level .pk-insight-level[data-level='1']"));

        assertThat(request.url()).contains("level=1").contains("view=full");
        assertThat(page.getAttribute("#insights-level .pk-insight-level[data-level='1']", "aria-pressed"))
                .isEqualTo("true");
        assertThat(page.getAttribute("#insights-level .pk-insight-level[data-level='0']", "aria-pressed"))
                .isEqualTo("false");
        // the rebuilt chart (min/max bands + avg) must come back up on the new level
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu'] canvas");
    }

    /**
     * A panel charting something other than the global interval is marked as such and
     * offers a way back; resetting must actually re-fetch the global level and drop the
     * marking, not just relabel the button group. Clicking a level inside one panel's own
     * group is purely local - it must not touch the toolbar or any other panel, unlike a
     * toolbar click (see switchingGlobalLevelRefetchesDataAndRebuildsCharts).
     */
    @Test
    void perPanelOverrideIsMarkedAndResettableAndDoesNotAffectOtherPanels() {
        openInsights();
        String cpu = "#insights-panels .pk-insight-panel[data-panel-id='cpu']";
        String load = "#insights-panels .pk-insight-panel[data-panel-id='load']";
        page.waitForSelector(cpu + " canvas");
        page.waitForSelector(load + " canvas");
        assertThat(page.locator(cpu + ".pk-insight-panel--overridden").count()).isZero();
        assertThat(page.isVisible(cpu + " .pk-insight-panel-reset")).isFalse();

        page.waitForRequest(
                "**/api/insights/data?level=1&view=full",
                () -> page.click(cpu + " .pk-insight-panel-levels .pk-insight-level[data-level='1']"));

        assertThat(page.locator(cpu + ".pk-insight-panel--overridden").count()).isEqualTo(1);
        assertThat(page.isVisible(cpu + " .pk-insight-panel-reset")).isTrue();
        assertThat(page.getAttribute(
                        cpu + " .pk-insight-panel-levels .pk-insight-level[data-level='1']", "aria-pressed"))
                .isEqualTo("true");
        // a per-panel override leaves the toolbar, and every other panel, exactly where they were
        assertThat(page.getAttribute("#insights-level .pk-insight-level[data-level='0']", "aria-pressed"))
                .isEqualTo("true");
        assertThat(page.locator(load + ".pk-insight-panel--overridden").count()).isZero();
        assertThat(page.getAttribute(
                        load + " .pk-insight-panel-levels .pk-insight-level[data-level='0']", "aria-pressed"))
                .isEqualTo("true");

        page.click(cpu + " .pk-insight-panel-reset");

        page.waitForSelector(cpu + " canvas");
        assertThat(page.locator(cpu + ".pk-insight-panel--overridden").count()).isZero();
        assertThat(page.isVisible(cpu + " .pk-insight-panel-reset")).isFalse();
        assertThat(page.getAttribute(
                        cpu + " .pk-insight-panel-levels .pk-insight-level[data-level='0']", "aria-pressed"))
                .isEqualTo("true");
    }

    /**
     * A drag-selection on any one chart's x-axis applies the same absolute epoch window to
     * every chart, whatever level each one charts at - not just the one dragged on. Each
     * panel reads its own window back off its own uPlot instance's setScale hook onto its
     * own element (data-zoom-min/-max, see insights-chart.js) - the two panels landing on
     * the exact same numbers is what proves the broadcast, not just the click handler
     * having fired.
     */
    @Test
    void dragZoomOnOneChartSyncsTheSameWindowToEveryOtherChart() {
        openInsights();
        String cpu = "#insights-panels .pk-insight-panel[data-panel-id='cpu']";
        String load = "#insights-panels .pk-insight-panel[data-panel-id='load']";
        page.waitForSelector(cpu + " canvas");
        page.waitForSelector(load + " canvas");
        assertThat(page.isVisible("#insights-zoom-reset")).isFalse();

        double cpuSpanBefore = chartedSpan(cpu);
        dragZoomOnChart(cpu);
        waitForZoomIn(cpu, cpuSpanBefore);

        String cpuMin = page.getAttribute(cpu, "data-zoom-min");
        String cpuMax = page.getAttribute(cpu, "data-zoom-max");
        assertThat(page.getAttribute(load, "data-zoom-min")).isEqualTo(cpuMin);
        assertThat(page.getAttribute(load, "data-zoom-max")).isEqualTo(cpuMax);
        assertThat(page.isVisible("#insights-zoom-reset")).isTrue();
    }

    /**
     * uPlot's own selection is a 7% black wash with no edge, which a dark card swallows. The
     * chart draws it from the theme instead: a wash of the theme's ink between two edges in
     * the axis colour.
     */
    @Test
    void theDragSelectionIsDrawnInTheThemesOwnColours() {
        List<String> drawnWith = dragSelectionStyleIn("dark");

        String edge = resolvedVar(null, "--pk-text-muted");
        assertThat(drawnWith).containsExactly("1px", edge, "1px", edge, "rgba(230, 237, 243, 0.16)");
    }

    @Test
    void theDragSelectionHasItsOwnWashInTheLightTheme() {
        List<String> drawnWith = dragSelectionStyleIn("light");

        String edge = resolvedVar(null, "--pk-text-muted");
        assertThat(drawnWith).containsExactly("1px", edge, "1px", edge, "rgba(13, 17, 23, 0.1)");
    }

    /** The selection's edges are borders, and a border is drawn however narrow its box: at rest the box has no height. */
    @Test
    void noSelectionIsDrawnWhileNothingIsDragged() {
        openInsights();
        page.waitForSelector(CPU_PANEL + " canvas");
        Locator selection = page.locator(CPU_PANEL + " .u-select");
        String height = "selection => selection.getBoundingClientRect().height";
        assertThat(selection.evaluate(height)).as("before any drag").isEqualTo(0);

        double spanBefore = chartedSpan(CPU_PANEL);
        dragZoomOnChart(CPU_PANEL);
        waitForZoomIn(CPU_PANEL, spanBefore);

        assertThat(selection.evaluate(height)).as("after a drag").isEqualTo(0);
    }

    /**
     * The toolbar's zoom reset restores every chart to auto-fit/live-following, not just
     * the one it happened to be clicked from: the window has to actually widen back out to
     * the full data extent (uPlot's x scale does not auto-range itself back on a bare
     * {min:null, max:null} - see insights-chart.js's resetXScale), and the readouts, which
     * never stopped moving even while zoomed, keep moving after.
     *
     * <p>The stream is blocked for the zoom/reset portion on purpose: an ordinary live
     * tick's own redraw (resetScales=true, since it is not zoomed by then) auto-ranges the
     * x scale on its own within a couple hundred ms at this profile's level-0 tick rate,
     * which would mask a broken resetXScale behind a coincidental, unrelated redraw. Only
     * once the explicit reset is proven does the stream get let back in, to prove the tail
     * end - that everything is still live afterward, not wedged by having been zoomed.
     */
    @Test
    void resettingZoomRestoresLiveAutoFitOnEveryChart() {
        Runnable releaseStream = interceptUntilReleased("**/api/insights/stream", Route::abort);

        openInsights();
        String cpu = "#insights-panels .pk-insight-panel[data-panel-id='cpu']";
        page.waitForSelector(cpu + " canvas");

        double initialSpan = chartedSpan(cpu);
        dragZoomOnChart(cpu);
        waitForZoomIn(cpu, initialSpan);
        assertThat(page.isVisible("#insights-zoom-reset")).isTrue();

        double zoomedSpan = chartedSpan(cpu);
        page.click("#insights-zoom-reset");
        waitForZoomOut(cpu, zoomedSpan, 5000);
        assertThat(page.isVisible("#insights-zoom-reset")).isFalse();

        // live updates reach the readout again once the stream is let back in, exactly as
        // before a zoom/reset cycle - proves the reset did not leave anything wedged
        releaseStream.run();
        // Firefox gives up on the aborted stream for good (readyState CLOSED, see
        // insights-stream.js) where the other engines retry it themselves, so the reopen is
        // driven here rather than left to the 30s refresh cycle this wait would be racing.
        page.click("#refresh-btn");
        String value = cpu + " .pk-insight-current";
        page.waitForFunction("(selector) => document.querySelector(selector)?.textContent.trim()", value);
        String before = page.textContent(value);
        page.waitForFunction(
                "([selector, previous]) => {"
                        + "  const element = document.querySelector(selector);"
                        + "  return !!element && element.textContent !== previous"
                        + "      && element.classList.contains('pk-blink');"
                        + "}",
                List.of(value, before),
                new Page.WaitForFunctionOptions().setTimeout(15000));
        assertThat(page.textContent(value))
                .as("a live CPU reading moves after a zoom reset")
                .isNotEqualTo(before);
    }

    /**
     * uPlot's own double-click-to-reset gesture is redirected (see insights-chart.js) to
     * reset every chart, not just the one double-clicked - proven here by zooming from one
     * chart and double-clicking a different one.
     */
    @Test
    void doubleClickingAnyChartResetsZoomOnEveryChart() {
        openInsights();
        String cpu = "#insights-panels .pk-insight-panel[data-panel-id='cpu']";
        String load = "#insights-panels .pk-insight-panel[data-panel-id='load']";
        page.waitForSelector(cpu + " canvas");
        page.waitForSelector(load + " canvas");

        double cpuInitialSpan = chartedSpan(cpu);
        dragZoomOnChart(cpu);
        waitForZoomIn(cpu, cpuInitialSpan);
        double cpuZoomedSpan = chartedSpan(cpu);

        // uPlot's cursor overlay (.u-over) sits above the canvas and is what actually
        // receives pointer events - the element Playwright must click, not the canvas itself
        page.locator(load + " .u-over").dblclick();

        waitForZoomOut(cpu, cpuZoomedSpan);
        assertThat(page.isVisible("#insights-zoom-reset")).isFalse();
    }

    /**
     * While a level's ring fills, a tick moves the window's right edge and leaves the left one
     * where it was. The readback (data-zoom-min/-max, see insights-chart.js's setScale hook)
     * then writes the edge that moved and not the other. The chart is built through
     * createChart, the call a panel makes, on five samples and then given a sixth.
     */
    @Test
    void aTickThatMovesOneEdgeOfTheWindowWritesOnlyThatHook() {
        Object written = importModule("dashboard/tabs/insights-chart.js", """
            (async () => {
                await (await load('shared/uplot.js')).ensureUplot();
                const panel = document.createElement('div');
                panel.className = 'pk-insight-panel';
                const mount = panel.appendChild(document.createElement('div'));
                document.body.append(panel);
                const snapshot = count => ({count, intervalMs: 1000, endEpochMs: count * 1000,
                    series: {load: Array.from({length: count}, (_, i) => i)}});
                const written = [];
                new MutationObserver(records => written.push(...records.map(record => record.attributeName)))
                    .observe(panel, {attributeFilter: ['data-zoom-min', 'data-zoom-max']});
                // uPlot commits a scale change in a microtask
                const writtenSince = async () => {
                    await new Promise(resolve => setTimeout(resolve));
                    return written.splice(0);
                };
                const chart = m.createChart({
                    panel: {title: 'Load', unit: 'count', chart: 'line', series: [{id: 'load', label: 'Load'}]},
                    mount, level: 0, snapshot: snapshot(5),
                    showPercentiles: false, events: [], showMarkers: false,
                    dateOptions: () => ({locale: 'en-US', timeZone: 'UTC'}),
                    onZoom() {}, onZoomReset() {}
                });
                const built = await writtenSince();
                chart.setData(snapshot(6));
                const ticked = await writtenSince();
                chart.destroy();
                return [built, ticked];
            })()
            """);

        assertThat(written).isEqualTo(List.of(List.of("data-zoom-min", "data-zoom-max"), List.of("data-zoom-max")));
    }

    /**
     * A panel charting something other than the global interval is marked as such (see
     * dashboard.css); an inset box-shadow on the button group paints underneath the
     * buttons' own opaque backgrounds and never actually shows on screen, which a pure CSS
     * read would not catch - checked here as a real computed style, in both themes.
     */
    @Test
    void overriddenPanelHighlightIsActuallyVisibleInBothThemes() {
        openInsights();
        String cpu = "#insights-panels .pk-insight-panel[data-panel-id='cpu']";
        String cpuLevels = cpu + " .pk-insight-panel-levels";
        page.waitForSelector(cpu + " canvas");

        page.waitForRequest(
                "**/api/insights/data?level=1&view=full",
                () -> page.click(cpuLevels + " .pk-insight-level[data-level='1']"));
        page.waitForSelector(cpu + ".pk-insight-panel--overridden");

        assertThat(outlineWidth(cpuLevels))
                .as("override outline visible in light theme")
                .isNotEqualTo("0px");

        page.click("#theme-toggle");
        assertThat(page.getAttribute("html", "data-theme")).isEqualTo("dark");
        assertThat(outlineWidth(cpuLevels))
                .as("override outline visible in dark theme")
                .isNotEqualTo("0px");
    }

    /**
     * The toolbar's global aggregation level is URL state like any other tab filter
     * (url-state.js): a deep link must restore it, not just land on the tab at the
     * default level - and the panels must actually chart at it, not merely have the
     * toolbar highlight moved.
     */
    @Test
    void deepLinkRestoresTheGlobalAggregationLevel() {
        openDashboard("#insights?level=1", "#insights-level .pk-insight-level[data-level='1'][aria-pressed='true']");

        assertThat(page.getAttribute("#insights-level .pk-insight-level[data-level='0']", "aria-pressed"))
                .isEqualTo("false");
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu'] canvas");
    }

    /**
     * Level values from the URL are validated against the configured levels (same rule
     * as traces.js's bucket fallback): a stale or hand-mangled level must fall back to
     * the first configured level instead of pinning every panel to a level that has no
     * data endpoint behind it.
     */
    @Test
    void bogusLevelInTheUrlFallsBackToTheFirstConfiguredLevel() {
        openDashboard("#insights?level=99", "#insights-level .pk-insight-level");

        assertThat(page.getAttribute("#insights-level .pk-insight-level[data-level='0']", "aria-pressed"))
                .isEqualTo("true");
    }

    /**
     * Switching the global level writes it to the URL via replaceState (url-state.js's
     * push/replace rule - a filter change never adds a Back stop), and switching back to
     * the first configured level - the default - takes the param out again so a clean
     * state yields a clean "#insights" hash.
     */
    @Test
    void switchingTheGlobalLevelWritesItToTheUrlWithoutPushingHistory() {
        openInsights();
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu'] canvas");
        int historyLengthBefore = ((Number) page.evaluate("() => window.history.length")).intValue();

        page.click("#insights-level .pk-insight-level[data-level='1']");
        page.waitForFunction("() => window.location.hash.includes('level=1')");

        int historyLengthAfter = ((Number) page.evaluate("() => window.history.length")).intValue();
        assertThat(historyLengthAfter).isEqualTo(historyLengthBefore);

        page.click("#insights-level .pk-insight-level[data-level='0']");
        page.waitForFunction("() => !window.location.hash.includes('level=')");
        assertThat(page.url()).endsWith("#insights");
    }

    /**
     * The percentiles/restarts checkboxes and per-panel level overrides are URL state
     * like the global level: a deep link restores all of them, the toolbar stays at the
     * default global level, and the overridden panel actually charts at its own level
     * (its level-1 data is fetched), not merely has its buttons repainted.
     */
    @Test
    void deepLinkRestoresTheCheckboxesAndAPanelOverride() {
        Request request = page.waitForRequest(
                "**/api/insights/data?level=1&view=full",
                () -> page.navigate(dashboardUrl("#insights?percentiles=1&restarts=0&panels=cpu:1")));
        assertThat(request.url()).contains("level=1");

        String cpu = "#insights-panels .pk-insight-panel[data-panel-id='cpu']";
        page.waitForSelector(cpu + ".pk-insight-panel--overridden");
        assertThat(page.isChecked("#insights-percentiles")).isTrue();
        assertThat(page.isChecked("#insights-markers")).isFalse();
        assertThat(page.getAttribute(
                        cpu + " .pk-insight-panel-levels .pk-insight-level[data-level='1']", "aria-pressed"))
                .isEqualTo("true");
        assertThat(page.isVisible(cpu + " .pk-insight-panel-reset")).isTrue();
        // the override is the panel's own; the toolbar and its neighbours stay at the default
        assertThat(page.getAttribute("#insights-level .pk-insight-level[data-level='0']", "aria-pressed"))
                .isEqualTo("true");
        assertThat(page.locator("#insights-panels .pk-insight-panel[data-panel-id='load']"
                                + ".pk-insight-panel--overridden")
                        .count())
                .isZero();
    }

    /**
     * Checkbox and per-panel override changes rewrite the URL in place (replace, never
     * push - url-state.js's rule), and every value returning to its default takes its
     * param out again so a clean state yields a clean "#insights" hash.
     */
    @Test
    void togglingCheckboxesAndOverridesRewritesTheUrlInPlace() {
        openInsights();
        String cpu = "#insights-panels .pk-insight-panel[data-panel-id='cpu']";
        page.waitForSelector(cpu + " canvas");
        int historyLengthBefore = ((Number) page.evaluate("() => window.history.length")).intValue();

        page.check("#insights-percentiles");
        page.waitForFunction("() => window.location.hash.includes('percentiles=1')");
        page.uncheck("#insights-markers");
        page.waitForFunction("() => window.location.hash.includes('restarts=0')");
        page.waitForRequest(
                "**/api/insights/data?level=1&view=full",
                () -> page.click(cpu + " .pk-insight-panel-levels .pk-insight-level[data-level='1']"));
        page.waitForFunction("() => new URLSearchParams(window.location.hash.split('?')[1]).get('panels') === 'cpu:1'");
        assertThat(((Number) page.evaluate("() => window.history.length")).intValue())
                .isEqualTo(historyLengthBefore);

        page.uncheck("#insights-percentiles");
        page.check("#insights-markers");
        page.click(cpu + " .pk-insight-panel-reset");
        page.waitForFunction("() => window.location.hash === '#insights'");
    }

    /**
     * Bogus checkbox values and override entries (an unconfigured level, an unknown
     * panel) fall back to their defaults, and the URL is corrected to the state that
     * actually restored - same as the lifecycle pager's out-of-range page.
     */
    @Test
    void bogusCheckboxAndOverrideValuesFallBackAndSelfCorrect() {
        openDashboard(
                "#insights?percentiles=yes&restarts=nope&panels=cpu:99,ghost:1",
                "#insights-panels .pk-insight-panel[data-panel-id='cpu']");

        assertThat(page.isChecked("#insights-percentiles")).isFalse();
        assertThat(page.isChecked("#insights-markers")).isTrue();
        assertThat(page.locator("#insights-panels .pk-insight-panel--overridden")
                        .count())
                .isZero();
        page.waitForFunction("() => window.location.hash === '#insights'");
    }

    @Test
    void rapidLevelSwitchingLeavesEveryPanelCharted() {
        openInsights();
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu'] canvas");
        // The canvas the second rebuild has to replace: waiting for "a canvas" alone is
        // satisfied by the one already on screen, whatever the switching did to it.
        page.evaluate("() => document.querySelectorAll('#insights-panels canvas')"
                + ".forEach(canvas => canvas.dataset.beforeSwitching = 'yes')");

        // both switches must land inside the first rebuild's data fetch - dispatched in
        // one task, since two real clicks can straddle it instead
        page.evaluate("() => [...document.querySelectorAll('#insights-level .pk-insight-level')]"
                + ".filter(button => ['1', '0'].includes(button.dataset.level))"
                + ".sort((a, b) => b.dataset.level - a.dataset.level)"
                + ".forEach(button => button.click())");

        page.waitForFunction("() => { const canvas = document.querySelector('#insights-panels"
                + " .pk-insight-panel[data-panel-id=\"cpu\"] canvas');"
                + " return canvas && !canvas.dataset.beforeSwitching; }");
        // A panel below the fold has its chart destroyed and not rebuilt until it scrolls into
        // view, so the check is that no chart from before the switch is still on screen.
        assertThat(page.locator("#insights-panels canvas[data-before-switching]")
                        .count())
                .isZero();
        assertThat(page.getAttribute("#insights-level .pk-insight-level[data-level='0']", "aria-pressed"))
                .as("the last switch wins, however the rebuilds interleaved")
                .isEqualTo("true");
    }

    /**
     * An init() that fails after the stream is opened leaves the reconnect flag set - the
     * dead stream's error event sets it - and teardown() has to clear it with everything
     * else. Otherwise the retry's brand-new stream resyncs on its very first open, before
     * a single delta has been missed: a redundant round trip against a mirror that was
     * just filled. The extra fetch of the restart markers is what that resync is visible
     * as, so the retry is expected to ask for them exactly once, its own load.
     *
     * <p>The failure is provoked by blocking the stream (the flag) and the level-0
     * snapshot (the throw), and the assertion waits for a live tick first: a tick can
     * only arrive after the open the spurious resync would have ridden on.
     */
    @Test
    void aStreamThatDiedDuringAFailedInitDoesNotMakeTheRetryResyncOnItsFirstOpen() {
        List<String> initFailures = new ArrayList<>();
        page.onConsoleMessage(message -> {
            if (message.text().contains("Insights tab failed to initialise")) {
                initFailures.add(message.text());
            }
        });
        Runnable releaseStream = interceptUntilReleased("**/api/insights/stream", Route::abort);
        Runnable releaseData = interceptUntilReleased("**/api/insights/data**", Route::abort);

        openDashboard();
        page.click("#insights-tab-btn");
        page.waitForCondition(() -> !initFailures.isEmpty());

        releaseData.run();
        releaseStream.run();
        List<String> markerLoads = new ArrayList<>();
        page.onRequest(request -> {
            if (request.url().contains("/api/lifecycle/events")) {
                markerLoads.add(request.url());
            }
        });

        page.click("#overview-tab-btn");
        page.click("#insights-tab-btn");
        String readout = "#insights-panels .pk-insight-panel[data-panel-id='cpu'] .pk-insight-current";
        page.waitForFunction(
                "(selector) => document.querySelector(selector)?.classList.contains('pk-blink')",
                readout,
                new Page.WaitForFunctionOptions().setTimeout(15000));

        assertThat(markerLoads).hasSize(1);
    }

    /**
     * A stream the browser has given up on (readyState CLOSED - the endpoint answering 404
     * behind a proxy, say; a 404 makes EventSource fail the connection instead of retrying)
     * is otherwise indistinguishable from a quiet application: the readouts just stop
     * moving. The tab says so, and the dashboard's own refresh (the same render() the 30s
     * timer calls) opens a new stream once the endpoint answers again, resyncing the
     * mirrored rings on its open so the readouts move once more.
     */
    @Test
    void aClosedStreamIsAnnouncedAndReopenedByTheRefreshCycle() {
        Runnable releaseStream = interceptUntilReleased(
                "**/api/insights/stream", route -> route.fulfill(new Route.FulfillOptions().setStatus(404)));
        openInsights();

        page.waitForSelector("#insights-stream-stopped");
        assertThat(page.textContent("#insights-stream-stopped")).contains("Live updates stopped");

        releaseStream.run();
        page.click("#refresh-btn");
        page.waitForSelector(
                "#insights-stream-stopped", new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN));

        String value = "#insights-panels .pk-insight-panel[data-panel-id='cpu'] .pk-insight-current";
        String before = page.textContent(value);
        waitForAPushedTick(value, before);
    }

    /**
     * A hidden Insights tab holds no connection. Leaving closes the stream and keeps the
     * mirrored rings. Coming back opens a new stream, whose open fetches what the mirror
     * missed (the restart markers lead that resync, and nothing else on the page asks for
     * them), and the readouts move again.
     */
    @Test
    void theStreamClosesWhileAnotherTabShowsAndResumesOnReturn() {
        recordEventSources();
        openInsights();
        page.waitForFunction("() => window.__pkStreams[0]?.readyState === 1");

        dashboard.openTab("overview");
        page.waitForFunction("() => window.__pkStreams[0].readyState === 2");

        page.waitForRequest("**/api/lifecycle/events", () -> dashboard.openTab("insights"));
        page.waitForFunction("() => window.__pkStreams.length === 2 && window.__pkStreams[1].readyState === 1");
        String value = "#insights-panels .pk-insight-panel[data-panel-id='cpu'] .pk-insight-current";
        waitForAPushedTick(value, page.textContent(value));
    }

    /**
     * The config is held at its route until the reader has left for Overview, so the tab
     * finishes initialising behind it, where nobody reads a chart: it opens no stream there,
     * and the return opens the one. The page has both answers (this tab's and the tile
     * row's) once their bodies have finished and one more task has run.
     */
    @Test
    void leavingBeforeTheConfigArrivesOpensNoStream() {
        recordEventSources();
        List<String> configAnswers = new ArrayList<>();
        page.onRequestFinished(request -> {
            if (request.url().endsWith("/api/insights/config")) {
                configAnswers.add(request.url());
            }
        });
        ParkedRequest tabRequest = parkFirst("**/api/insights/config");
        page.navigate(dashboardUrl("#insights"));
        tabRequest.awaitParked();

        page.click(Dashboard.tabButton("overview"));
        tabRequest.resume();
        page.waitForCondition(() -> configAnswers.size() == 2);
        page.evaluate("() => new Promise(resolve => setTimeout(resolve))");

        assertThat(eventSourcesOpened()).as("streams opened behind Overview").isZero();

        dashboard.openTab("insights");
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu']");
        assertThat(eventSourcesOpened()).as("streams opened by the return").isEqualTo(1);
    }

    /**
     * A hash change that stays on the tab (Back to a link that names another level, say) shows
     * the tab again with no hide in between. The stream it has open is the one it keeps.
     */
    @Test
    void aHashChangeThatStaysOnTheTabKeepsTheStreamItHas() {
        recordEventSources();
        openInsights();
        page.waitForFunction("() => window.__pkStreams[0]?.readyState === 1");

        page.evaluate("() => { window.location.hash = '#insights?level=1'; }");
        page.waitForSelector("#insights-level .pk-insight-level[data-level='1'][aria-pressed='true']");

        assertThat(eventSourcesOpened()).isEqualTo(1);
        assertThat(page.evaluate("() => window.__pkStreams[0].readyState")).isEqualTo(1);
    }

    /**
     * Without its config the tab has nothing to draw, and it says so where the panels go. The
     * next refresh asks again, and the panels take the message's place.
     */
    @Test
    void aConfigThatFailsIsReportedOnTheTab() {
        Runnable releaseConfig = interceptUntilReleased(
                "**/api/insights/config", route -> route.fulfill(new Route.FulfillOptions().setStatus(500)));

        page.navigate(dashboardUrl("#insights"));
        page.waitForSelector("#insights-panels .pk-empty");
        assertThat(page.textContent("#insights-panels .pk-empty")).isEqualTo("Insights are unavailable: HTTP 500");
        assertThat(page.evaluate("() => document.querySelector('#insights-panels .pk-empty').offsetWidth"
                        + " === document.getElementById('insights-panels').clientWidth"))
                .as("the message spans the tab instead of sitting in one card's column")
                .isEqualTo(true);

        releaseConfig.run();
        page.click("#refresh-btn");
        page.waitForSelector("#insights-panels .pk-insight-panel");
        assertThat(page.locator("#insights-panels .pk-empty").count()).isZero();
    }

    /** A card whose chart library does not arrive says so, instead of staying blank. */
    @Test
    void aChartThatCannotLoadSaysSoOnItsCard() {
        page.route(UPLOT_SCRIPT, Route::abort);
        openInsights();

        page.waitForSelector(CPU_PANEL + " .pk-insight-empty");
        assertThat(page.textContent(CPU_PANEL + " .pk-insight-empty")).isEqualTo("Chart could not be loaded");
        assertThat(page.locator(CPU_PANEL + " canvas").count()).isZero();
    }

    /**
     * A card asks for its chart again when it comes back into view, and the chart takes the
     * note's place. The last card starts below the fold in this viewport, so showing it scrolls
     * the first one away.
     */
    @Test
    void aChartThatLoadsOnALaterTryTakesTheNotesPlace() {
        page.setViewportSize(1000, 600);
        Runnable releaseLibrary = interceptUntilReleased(UPLOT_SCRIPT, Route::abort);
        openInsights();
        page.waitForSelector(CPU_PANEL + " .pk-insight-empty");

        releaseLibrary.run();
        String lastPanel = "#insights-panels .pk-insight-panel[data-panel-id='log-events']";
        page.locator(lastPanel).scrollIntoViewIfNeeded();
        page.waitForSelector(lastPanel + " canvas");
        page.locator(CPU_PANEL).scrollIntoViewIfNeeded();
        page.waitForSelector(CPU_PANEL + " canvas");

        assertThat(page.locator(CPU_PANEL + " .pk-insight-empty").count()).isZero();
    }
}
