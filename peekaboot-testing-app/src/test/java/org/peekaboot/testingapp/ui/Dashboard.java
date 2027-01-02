package org.peekaboot.testingapp.ui;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.ColorScheme;
import com.microsoft.playwright.options.WaitForSelectorState;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** The dashboard's tab strip and the panels it switches between (dashboard/main.js). */
final class Dashboard {

    /** One listed trace row; the Traces tab renders this once the listing holds anything. */
    static final String TRACE_ITEM = "#traces-list .pk-trace-item";

    /**
     * The selector each tab renders once its own data has arrived. {@code #<id>-tab.active}
     * only proves the panel is showing, not that its show() has populated it, so a tab is
     * opened against this instead. The Traces tab counts as rendered with an empty list too:
     * the list is shared with every class, so which trace a test needs is its own business
     * (see {@link #awaitListedTrace}).
     */
    private static final Map<String, String> TAB_READY_SELECTOR = Map.ofEntries(
            Map.entry("overview", "#memory-info .pk-meter__fill"),
            Map.entry("insights", "#insights-panels .pk-insight-panel"),
            Map.entry("lifecycle", "#lifecycle-runs .pk-table--card tbody tr"),
            Map.entry("health", "#health-calls tbody, #no-health-calls:not([hidden])"),
            Map.entry("traces", TRACE_ITEM + ", #no-traces:not(.hidden)"),
            Map.entry("systems", "#systems-outgoing .pk-table--card tbody tr, #systems-outgoing .pk-empty"),
            Map.entry("meters", "#meters-list .pk-group"),
            Map.entry("sql-studio", "#sql-studio-pool .pk-insight-tile"),
            Map.entry("environment", "#property-sources .pk-group__header"),
            Map.entry("flyway", "#flyway-timeline .pk-table tbody tr"),
            Map.entry("liquibase", "#liquibase-changesets .pk-table tbody tr"),
            Map.entry("loggers", "#loggers-list .pk-group"),
            Map.entry("config", "#config-groups .pk-group__header"),
            Map.entry("scheduled-tasks", "#scheduled-tasks-groups .pk-group"));

    /**
     * JS predicate: the tab's panel has finished its fade-in. A tab renders the moment it is
     * shown and keeps what it rendered while hidden, so a ready selector can match mid-fade,
     * and axe blends that opacity into every contrast it measures. Only the panel's own
     * animations count, since pulses inside it never finish. Colour transitions anywhere on the
     * page count too: a theme change fades the card backgrounds, and axe reads the colours
     * mid-fade.
     */
    private static final String PANEL_FADED_IN = """
            id => document.getElementById(id + '-tab').getAnimations().every(a => a.playState === 'finished')
                && document.getAnimations().every(a => !(a instanceof CSSTransition) || a.playState === 'finished')""";

    private final Page page;

    Dashboard(Page page) {
        this.page = page;
    }

    static String tabButton(String tabId) {
        return ".pk-tab[data-tab='" + tabId + "']";
    }

    /** Clicks the tab's button and waits for the tab to render its data and finish fading in. */
    void openTab(String tabId) {
        String ready = tabReadySelector(tabId);
        page.click(tabButton(tabId));
        page.waitForSelector(ready);
        awaitFadedIn(tabId);
    }

    /** Waits until the tab's panel has finished its fade-in; see {@link #PANEL_FADED_IN}. */
    void awaitFadedIn(String tabId) {
        page.waitForFunction(PANEL_FADED_IN, tabId);
    }

    /**
     * Waits until the dashboard wears {@code scheme} and has finished fading into it. An open dashboard applies a
     * changed OS preference only when the browser's event arrives; before that no fade runs, so
     * {@link #awaitFadedIn} alone returns too early.
     */
    void awaitColorScheme(ColorScheme scheme, String tabId) {
        page.waitForSelector("html[data-theme='" + scheme.name().toLowerCase(Locale.ROOT) + "']");
        awaitFadedIn(tabId);
    }

    /** What the tab renders once its own data has arrived, for a test that lands on it some other way. */
    static String tabReadySelector(String tabId) {
        String ready = TAB_READY_SELECTOR.get(tabId);
        if (ready == null) {
            throw new IllegalArgumentException("no ready selector known for tab '" + tabId + "'");
        }
        return ready;
    }

    void openTracesTab() {
        openTab("traces");
    }

    /** The tab ids the strip is showing; main.js hides the button of a tab isAvailable() rejected. */
    @SuppressWarnings("unchecked")
    List<String> visibleTabs() {
        return (List<String>) page.evaluate("() => Array.from(document.querySelectorAll('#main-tabs .pk-tab'))"
                + ".filter(tab => !tab.classList.contains('hidden')).map(tab => tab.dataset.tab)");
    }

    String selectedTab() {
        return (String)
                page.evaluate("() => document.querySelector('#main-tabs .pk-tab[aria-selected=\"true\"]').dataset.tab");
    }

    /** The listed row of one trace; the list is shared with every class, so a test opens its own. */
    static String traceItem(String traceId) {
        return TRACE_ITEM + "[data-trace-id='" + traceId + "']";
    }

    /**
     * The listed row of one trace's own async subtree, rooted at {@code subtreeRootSpanId}.
     * A trace with an async subtree lists two rows sharing the same trace id, and Playwright's
     * strict mode refuses to click or read through a locator that resolves to both - this
     * selector picks the one row out.
     */
    static String asyncTraceItem(String traceId, String subtreeRootSpanId) {
        return traceItem(traceId) + "[data-subtree-root-span-id='" + subtreeRootSpanId + "']";
    }

    void awaitListedTrace(String traceId) {
        page.waitForSelector(traceItem(traceId));
    }

    /** Waits until exactly {@code count} rows are listed for {@code traceId} - see {@link #asyncTraceItem}. */
    void awaitListedTraceRowCount(String traceId, int count) {
        page.waitForFunction(
                "([selector, expected]) => document.querySelectorAll(selector).length === expected",
                List.of(traceItem(traceId), count));
    }

    /**
     * Opens the listed trace's overlay through its own row, the way a reader does, and
     * waits for its tab strip: render() is where trace-detail.js builds the strip and takes
     * focus, so a click or a Tab before that has nothing to land on.
     */
    void openListedTrace(String traceId) {
        openListedTrace(traceItem(traceId), traceId);
    }

    /**
     * {@link #openListedTrace(String)}, through a specific row rather than the trace's own -
     * see {@link #asyncTraceItem} for the trace id two rows can share.
     */
    void openListedTrace(String rowSelector, String traceId) {
        page.click(rowSelector + " .pk-trace-item__open");
        TraceOverlay overlay = new TraceOverlay(page);
        overlay.awaitTrace(traceId);
        overlay.waitFor(".pk-tab");
    }

    /** The Config tab's group for one {@code @ConfigurationProperties} prefix, as a {@link #kvValue} container. */
    static String configGroup(String prefix) {
        String name = exactly(prefix).pattern().replace("\\", "\\\\");
        return "#config-groups .pk-group:has(.pk-group__name:text-matches(\"" + name + "\"))";
    }

    /** The value of the {@code .pk-kv} row under {@code container} whose key reads exactly {@code key}. */
    String kvValue(String container, String key) {
        return kvValueCell(container, key).textContent();
    }

    /** Waits for that row's value to read exactly {@code expected}; the row may sit in a collapsed group. */
    void awaitKvValue(String container, String key, String expected) {
        kvValueCell(container, key)
                .filter(new Locator.FilterOptions().setHasText(exactly(expected)))
                .waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED));
    }

    /**
     * Located through text filters rather than {@code :text-is()}: that pseudo-class reads an
     * element's immediate text nodes only, and a key the tab's filter has highlighted keeps
     * its text inside a {@code <mark>} child.
     */
    private Locator kvValueCell(String container, String key) {
        Locator keyCell = page.locator(".pk-kv__key").filter(new Locator.FilterOptions().setHasText(exactly(key)));
        return page.locator(container + " .pk-kv")
                .filter(new Locator.FilterOptions().setHas(keyCell))
                .locator(".pk-kv__value");
    }

    /** A whole-text match; the pattern reaches the browser as a JS RegExp, so it is escaped by hand. */
    private static Pattern exactly(String text) {
        return Pattern.compile("^" + text.replaceAll("[\\\\^$.|?*+()\\[\\]{}]", "\\\\$0") + "$");
    }
}
