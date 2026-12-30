package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Mouse;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.WaitForSelectorState;
import io.micrometer.tracing.Span;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.peekaboot.fixtures.OutcomeFixtureController;
import org.peekaboot.testingapp.Scheduler;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.integration.OrderFixtures;
import org.peekaboot.testingapp.integration.ScheduledJobs;
import org.peekaboot.testingapp.integration.TestSpans;
import org.peekaboot.testingapp.integration.TraceShapes;
import org.peekaboot.testingapp.order.OrderReconciler;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

class TracesTabIT extends PlaywrightTestBase {

    @Autowired
    private ScheduledTaskHolder scheduledTaskHolder;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    @Autowired
    private PeekabootTracingProperties tracingProperties;

    @Autowired
    private TraceStore traceStore;

    private static final Pattern TRACES_PAGE_SIZE_PARAM = Pattern.compile("[?&]limit=(\\d+)");

    /** Mirrors PAGE_SIZE in traces.js: the limit of a listing's first request, and what Load more adds to it. */
    private static final int TRACES_PAGE_SIZE = 50;

    /** Mirrors MAX_DEPTH in traces.js, which is the most rows the listing endpoint serves in one answer. */
    private static final int TRACES_MAX_DEPTH = 10_000;

    private static final String LOAD_MORE = "#traces-load-more";

    /** OrderService.listOrders' deliberate N+1: findByOrderId, countByOrderId, existsById. */
    private static final int QUERIES_PER_ORDER = 3;

    /** The orders the N+1 test seeds: the H2 database starts empty, so a single order bounds nothing. */
    private static final int N_PLUS_ONE_ORDERS = 8;

    /** The shared query stat on a listed trace row (trace-stats.js): grouped, like every other count. */
    private static final Pattern QUERY_STAT = Pattern.compile("([\\d,.]+) quer(?:y|ies)");

    /** A duration as format.js renders it: a number and its unit ("850ms", "1.23s", "1.50m"). */
    private static final Pattern RENDERED_DURATION = Pattern.compile("([0-9.]+)(ms|s|m)$");

    /** The traces a test wrote for itself alone, which leave the shared store with the test. */
    private final List<String> probeTraceIds = new ArrayList<>();

    @AfterEach
    void discardProbes() {
        probeTraceIds.forEach(traceStore::discard);
    }

    /**
     * Writes {@code count} one-span traces to the store and returns the hash that lists exactly
     * those: every root span carries one fresh name, and the {@code op} filter matches part of it.
     * The roots read as Redis upkeep, which makes them Maintenance traces. The default view every
     * other class lists leaves those out, so a burst of new rows pushes nobody's trace off its
     * first page. The hash lifts that exclusion.
     */
    private String storePagingProbes(int count) {
        String probe = "paging-probe-" + UUID.randomUUID();
        for (int i = 0; i < count; i++) {
            String traceId = probe + "-" + i;
            traceStore.addSpan(TestSpans.span(traceId, "root")
                    .named(probe)
                    .kind(Span.Kind.CLIENT)
                    .tag("db.system", "redis")
                    .tag("db.operation", "PING")
                    .build());
            probeTraceIds.add(traceId);
        }
        return "#traces?op=" + probe + "&excluded=none";
    }

    private void awaitListedRows(int count) {
        page.waitForFunction(
                "(expected) => document.querySelectorAll('#traces-list .pk-trace-item').length === expected", count);
    }

    /** Answers every listing request from here on with a 500. */
    private void failEveryListing() {
        page.route("**/api/traces?*", route -> route.fulfill(new Route.FulfillOptions().setStatus(500)));
    }

    /**
     * Puts a failed SCHEDULED_JOB trace in the store by running the sample app's failing
     * job, and returns its id once the Errors bucket lists it - the same reasoning as
     * seedAnHttpTrace for a test that opens that bucket. TraceDeepLinkIT fires the same job
     * against the same store, so the wait names the run this call fired.
     */
    private String seedAnErrorTrace() {
        String traceId = ScheduledJobs.run(scheduledTaskHolder, Scheduler.class, "fixedRate");
        return awaitListedTrace("bucket=errors", "trace => trace.traceId === '" + traceId + "'");
    }

    /** One order with one line. */
    private CustomerOrder seedAnOrder() {
        return OrderFixtures.seedOrder(
                orderRepository, orderLineRepository, 1L, "PLACED", 1, "PK-TABS-", "WIDGET-TABS");
    }

    /** The millis behind a rendered duration, so a row's own text can be compared with a threshold. */
    private static long durationMsOf(String rendered) {
        Matcher matcher = RENDERED_DURATION.matcher(rendered.trim());
        assertThat(matcher.find())
                .as("a rendered duration reads '<number><unit>': %s", rendered)
                .isTrue();
        double value = Double.parseDouble(matcher.group(1));
        return switch (matcher.group(2)) {
            case "ms" -> Math.round(value);
            case "s" -> Math.round(value * 1_000);
            default -> Math.round(value * 60_000);
        };
    }

    /** The Slow bucket's admission threshold, as the store was configured with it. */
    private long slowTraceThresholdMs() {
        return tracingProperties.getSlowTraceThreshold().toMillis();
    }

    /** A JS predicate on the trace JSON: a reconciler run's own trace, carrying its WARN about {@code order}. */
    private static String warnedAbout(CustomerOrder order) {
        return "trace => trace.summary.rootActionType === 'SCHEDULED_JOB' && (trace.data.logs || []).some(log => "
                + "log.level === 'WARN' && log.message === 'order " + order.getReference()
                + " is still PLACED and has not been acknowledged')";
    }

    /**
     * The ids of the orders in the shared database. Ids are never reused, so an id in two
     * snapshots names an order that existed for the whole time between them.
     */
    private Set<Long> orderIds() {
        Set<Long> ids = new HashSet<>();
        orderRepository.findAll().forEach(order -> ids.add(order.getId()));
        return ids;
    }

    /** Undoes {@link #seedAnOrder()}, so a test that seeds its own order leaves the shared H2 database as it found it. */
    private void deleteOrder(CustomerOrder order) {
        OrderFixtures.deleteOrder(orderRepository, orderLineRepository, order);
    }

    /** The page size traces.js asked the listing endpoint for. */
    private static int pageSizeOf(Response listing) {
        Matcher matcher = TRACES_PAGE_SIZE_PARAM.matcher(listing.url());
        assertThat(matcher.find())
                .as("traces.js names its page size: %s", listing.url())
                .isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    /**
     * The loading block sits above the bucket row, so showing it for a refresh of a list
     * already on screen pushes the controls and the list down for the round trip. Only the
     * tab's first fetch shows it.
     */
    @Test
    void aRefreshOfTheShownListKeepsTheLoadingBlockHidden() {
        openTracesTabWithATrace();
        page.evaluate("""
                () => {
                    window.pkLoadingShown = false;
                    const loading = document.getElementById('traces-loading');
                    new MutationObserver(() => {
                        if (!loading.classList.contains('hidden')) window.pkLoadingShown = true;
                    }).observe(loading, {attributes: true, attributeFilter: ['class']});
                }
                """);

        page.waitForResponse(response -> response.url().contains("/api/traces?"), () -> page.click("#refresh-btn"));
        page.waitForFunction("() => document.getElementById('traces-loading').classList.contains('hidden')");

        assertThat(page.evaluate("() => window.pkLoadingShown")).isEqualTo(false);
    }

    /**
     * A refresh brings the list up to date by key, so the row of a trace that did not change is
     * the same element afterwards and the reader's place in the list holds. The probe is on the
     * focused button: a rebuilt row carries none.
     */
    @Test
    void aFocusedTraceRowKeepsFocusAcrossARefresh() {
        String traceId = openTracesTabWithATrace();
        page.focus(Dashboard.traceItem(traceId) + " .pk-trace-item__open");
        page.evaluate("() => document.activeElement.dataset.probe = '1'");

        refreshLeavingFocusInPlace("**/api/traces?*");

        assertThat(page.evaluate("() => document.activeElement.dataset.probe"))
                .as("the focused element is still the row's open button")
                .isEqualTo("1");
    }

    /** A listed trace comes back unchanged with the next answer: only the reader's locale puts its row out of date. */
    @Test
    void aLocaleSwitchRedrawsTheStartTimeOfARowThatDidNotChange() {
        String traceId = openTracesTabWithATrace();
        Locator started = page.locator(Dashboard.traceItem(traceId) + " .pk-trace-item__time");
        String english = started.textContent();

        page.selectOption("#locale-select", "de-DE");
        page.waitForCondition(() -> !started.textContent().equals(english));

        assertThat(started.textContent())
                .as("the same instant, rendered in the chosen locale")
                .isNotEqualTo(english);
    }

    /**
     * The list starts at one page. While the answer says older rows exist, the list says how many
     * rows it shows and offers the next page, and the rows already on screen stay the elements
     * they were. The depth belongs to the filter: a bucket change starts over at one page.
     */
    @Test
    void olderRowsLoadOnRequestAndTheListSaysHowManyItShows() {
        openDashboard(storePagingProbes(60), Dashboard.TRACE_ITEM);

        assertThat(page.locator(Dashboard.TRACE_ITEM).count()).isEqualTo(TRACES_PAGE_SIZE);
        assertThat(page.locator("#traces-list .pk-trace-item__icon[aria-label='Maintenance']")
                        .count())
                .as("the probes are Maintenance rows, which the default view leaves out")
                .isEqualTo(TRACES_PAGE_SIZE);
        assertThat(page.textContent("#traces-shown")).isEqualTo("Showing the 50 newest rows");
        page.evaluate("() => { document.querySelector('#traces-list .pk-trace-item').dataset.probe = '1'; }");
        page.click(LOAD_MORE);
        awaitListedRows(60);
        assertThat(page.isHidden("#traces-more")).isTrue();
        assertThat(page.getAttribute("#traces-list .pk-trace-item", "data-probe"))
                .as("the first row is the element it was before the older rows came")
                .isEqualTo("1");

        page.click("#traces-bucket .pk-btn[data-bucket='errors']");
        page.waitForSelector("#no-traces:not(.hidden)");
        assertThat(page.isHidden("#traces-more")).isTrue();
        page.click("#traces-bucket .pk-btn[data-bucket='all']");
        page.waitForSelector(Dashboard.TRACE_ITEM);

        assertThat(page.locator(Dashboard.TRACE_ITEM).count()).isEqualTo(TRACES_PAGE_SIZE);
        assertThat(page.textContent("#traces-shown")).isEqualTo("Showing the 50 newest rows");
    }

    /**
     * The last page takes the button away. A reader who pressed it from the keyboard was at the end
     * of the list, and focus stays there instead of falling back to the top of the page.
     */
    @Test
    void theLastPageLoadedFromTheKeyboardLeavesFocusOnTheLastRow() {
        openDashboard(storePagingProbes(60), Dashboard.TRACE_ITEM);

        page.focus(LOAD_MORE);
        page.keyboard().press("Enter");
        awaitListedRows(60);

        assertThat(page.evaluate("() => document.activeElement === document.querySelector("
                        + "'#traces-list .pk-trace-item:last-child .pk-trace-item__open')"))
                .as("focus is on the last row's open button")
                .isEqualTo(true);
    }

    /**
     * A filter that arrives through the URL, a link from another tab or Back, starts at one page
     * like one a control set.
     */
    @Test
    void aFilterChangeThroughTheUrlListsOnePageAgain() {
        String probes = storePagingProbes(60);
        openDashboard(probes, Dashboard.TRACE_ITEM);
        page.click(LOAD_MORE);
        awaitListedRows(60);

        Response errors = page.waitForResponse(
                response -> response.url().contains("/api/traces?")
                        && response.url().contains("bucket=errors"),
                () -> page.evaluate("hash => { location.hash = hash; }", probes + "&bucket=errors"));

        assertThat(pageSizeOf(errors)).isEqualTo(TRACES_PAGE_SIZE);
    }

    /**
     * The listing endpoint serves no more than its bound in one answer, so that is as deep as the
     * tab goes: the button leaves and the hint says how to reach what is older. The store holds
     * fewer rows than the bound, so the answers here are the real ones with a {@code next} put in.
     */
    @Test
    void atTheListingsBoundTheButtonLeavesAndTheListSaysToNarrowTheFilter() {
        page.route("**/peekaboot/api/traces?*", route -> {
            APIResponse response = route.fetch();
            ObjectNode listing = (ObjectNode) readJson(response.text());
            listing.put("next", "older-rows-exist");
            route.fulfill(new Route.FulfillOptions().setResponse(response).setBody(listing.toString()));
        });
        openDashboard(storePagingProbes(1), Dashboard.TRACE_ITEM);

        int clicksToTheBound = (TRACES_MAX_DEPTH - TRACES_PAGE_SIZE) / TRACES_PAGE_SIZE;
        for (int click = 1; click < clicksToTheBound; click++) {
            page.waitForResponse("**/peekaboot/api/traces?*", () -> page.click(LOAD_MORE));
        }
        // Twice before an answer can hide the button: the second click asks for no more than the bound.
        page.evaluate(
                "() => { const more = document.getElementById('traces-load-more'); more.click(); more.click(); }");
        page.waitForSelector(LOAD_MORE, new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN));

        assertThat(page.textContent("#traces-shown"))
                .isEqualTo("Showing the 1 newest rows. Narrow the filter to reach older ones.");
        assertThat(page.isVisible("#traces-more")).isTrue();
    }

    /**
     * A listing that fails is reported in the list's place. The empty state left by the answer
     * before it would say something else about the same list, so it goes.
     */
    @Test
    void aFailedListingShowsTheErrorAlone() {
        openDashboard("#traces?op=no-such-" + UUID.randomUUID(), "#no-traces:not(.hidden)");
        failEveryListing();

        page.click("#traces-bucket .pk-btn[data-bucket='errors']");
        page.waitForSelector("#traces-list .pk-empty");

        assertThat(page.textContent("#traces-list .pk-empty")).startsWith("Failed to load traces");
        assertThat(page.isHidden("#no-traces")).isTrue();
    }

    /** The count under the list is of rows the error has replaced, so it goes with them. */
    @Test
    void aFailedListingTakesTheRowCountWithTheRows() {
        openDashboard(storePagingProbes(60), Dashboard.TRACE_ITEM);
        assertThat(page.isVisible("#traces-more")).isTrue();
        failEveryListing();

        page.click(LOAD_MORE);
        page.waitForSelector("#traces-list .pk-empty");

        assertThat(page.isHidden("#traces-more")).isTrue();
    }

    /**
     * tabStrip()'s {silent: true} option exists for this:
     * handleHashChange() calls mainTabs.select(tabId, {silent: true}) precisely
     * so that syncing the strip's visual selection on a hash-driven boot doesn't also
     * re-trigger onSelect() - which pushes a bare {tab} hash with no detail, and would
     * silently strip the "/deadbeef" segment off a URL like "#traces/deadbeef"
     * before expandTraceById() even runs. Deep-linking straight to a trace detail URL
     * (not clicking into it - clickingATraceOpensTheOverlayAndDeepLinks below goes
     * through context.openTrace, which pushes the detail itself and would self-correct
     * the hash even without silent) must land with the URL intact once routing settles.
     */
    @Test
    void deepLinkingDirectlyToATraceDetailPreservesTheDetailSegment() {
        openTraceDeepLink("deadbeef");
        overlay.waitFor(".pk-overlay__error");

        assertThat(page.url()).endsWith("#traces/deadbeef");
    }

    /**
     * Two things that look like they'd discriminate real bucket filtering, don't:
     * TraceInsightsService computes bucketCounts unconditionally (independent of the
     * requested bucket), so every bucket button's own count text is already correct
     * before any click - waiting on it resolves immediately and proves nothing. And
     * "every visible trace has .pk-badge--error" is not a valid predicate against real
     * data either: a trace still running is listed in Errors the moment it logs an ERROR
     * but reads IN PROGRESS until its root arrives, and an async row reports its own
     * subtree's outcome, so a task that succeeded lists there without the badge.
     * <p>
     * What genuinely differs between bucket responses is the item count, so the list is
     * checked against the count carried by the very response that rendered it: the
     * bucket count is app-global and uncapped, the list is capped at the page size, and
     * any class running alongside this one can log an ERROR between two requests. It has
     * to be the <em>filtered</em> count: the backend's default view leaves MAINTENANCE
     * out, and such a hidden trace that logs an ERROR is counted in {@code bucketCounts} but
     * never listed. The sanity assertion that the errors count is smaller than the all count
     * is what keeps this non-vacuous: the store always holds a mix of error and non-error
     * traces - the fixedRate() run below, whose ERROR log puts it in the errors bucket the
     * moment it is captured, alongside ordinary HTTP request traces for the dashboard's own
     * page loads.
     */
    @Test
    void tracesTabListsTracesAndBucketsThem() {
        seedAnErrorTrace();
        openTracesTabWithATrace();
        assertThat(page.textContent("#traces-bucket .pk-btn[data-bucket='all']"))
                .contains("All (");

        Response errorsResponse = page.waitForResponse(
                response -> response.url().contains("/api/traces?")
                        && response.url().contains("bucket=errors"),
                () -> page.click("#traces-bucket .pk-btn[data-bucket='errors']"));
        JsonNode errorsBucket = readJson(errorsResponse.text());
        JsonNode counts = errorsBucket.path("filteredBucketCounts");
        assertThat(counts.isObject())
                .as("the default view is a filter, so its listing carries the counts that match it")
                .isTrue();
        int errorsCount = counts.path("errors").asInt();
        int listedCount = errorsBucket.path("traces").size();

        assertThat(errorsCount).isPositive().isLessThan(counts.path("all").asInt());
        assertThat(pageSizeOf(errorsResponse))
                .as("mirrors the page size traces.js is written with")
                .isEqualTo(TRACES_PAGE_SIZE);
        assertThat(listedCount).isEqualTo(Math.min(errorsCount, TRACES_PAGE_SIZE));
        awaitListedRows(listedCount);
    }

    /**
     * The bucket buttons' counts are counts like any other: grouped, and in the dashboard's
     * locale. A request naming no type still gets the backend's default view (every type but
     * Maintenance, see TraceFilter.actionTypesOf), which counts as a
     * filter of its own - so {@code filteredBucketCounts} is what a bucket button reads even
     * on the very first, unfiltered load; the plain {@code bucketCounts} only ever reaches the
     * UI as the "/ total" denominator once the reader picks an explicit type or operation.
     * Nothing here selects the errors/type filter, so {@code userFiltered} is false and the
     * "All" button's label comes from {@code filteredBucketCounts.all} alone.
     *
     * <p>Proven on the real listing response's own {@code all} count, grouped with
     * 'ar-EG-u-nu-arab' - its Arabic-Indic digits differ from the browser's en-US ones
     * however small the count is - checked live with Intl in the page rather than
     * hard-coded, so this holds regardless of how many traces the shared store carries when
     * the suite runs.
     */
    @Test
    void tracesTabBucketCountsAreGroupedInTheDashboardsLocale() {
        page.addInitScript("localStorage.setItem('peekaboot-locale', 'ar-EG-u-nu-arab')");
        openDashboard();

        Response listing =
                page.waitForResponse(response -> response.url().contains("/api/traces?"), dashboard::openTracesTab);
        int all = readJson(listing.text())
                .path("filteredBucketCounts")
                .path("all")
                .asInt();

        assertThat(page.textContent("#traces-bucket .pk-btn[data-bucket='all']"))
                .isEqualTo("All (" + localeFormatted(all, "ar-EG-u-nu-arab") + ")");
    }

    /**
     * With up to four stat parts (spans, a query with its time, logs, a warning badge) plus
     * the row's id and its timestamp, a phone-width row must wrap between parts rather than
     * inside one - and {@code .pk-trace-item}'s own {@code overflow: hidden} must not clip a
     * part off the row's right edge either way.
     *
     * <p>Driven by a real {@link OrderReconciler#reconcileOrders()} run rather than a
     * rewritten listing response: against a PLACED order it seeds itself (the test profile
     * disables Flyway, so V4__order-data.sql's fixture rows never load here), it issues one
     * query (findAll()), logs an INFO summary and a WARN for that order, so its own trace
     * carries every part this row can show except an error badge - reconcileOrders() logs
     * no ERROR. The order is seeded first and removed in a {@code finally}:
     * {@code reconcileOrders()} never moves an order out of PLACED, and the H2 database is
     * shared by every IT the context cache reuses, so leaving it behind would permanently raise
     * every later real run's warning count.
     */
    @Test
    void tracesRowStatsFitAPhoneViewportWithoutWrappingOrClippingAPart() {
        page.setViewportSize(375, 800);
        CustomerOrder order = seedAnOrder();
        try {
            String traceId = ScheduledJobs.run(scheduledTaskHolder, OrderReconciler.class, "reconcileOrders");
            awaitTrace(traceId, warnedAbout(order));

            openDashboard();
            dashboard.openTracesTab();
            dashboard.awaitListedTrace(traceId);

            Object misfits = page.evaluate("""
                    selector => {
                        const row = document.querySelector(selector);
                        const rowRight = row.getBoundingClientRect().right;
                        return [...row.children].flatMap(part => {
                            const rect = part.getBoundingClientRect();
                            const problems = [];
                            if (rect.right > rowRight + 1) problems.push('past the row edge');
                            if (part.getClientRects().length > 1) problems.push('wraps inside itself');
                            return problems.length ? [part.textContent + ': ' + problems.join(', ')] : [];
                        });
                    }
                    """, Dashboard.traceItem(traceId) + " .pk-trace-item__stats");
            @SuppressWarnings("unchecked")
            List<Object> misfitParts = (List<Object>) misfits;
            assertThat(misfitParts).isEmpty();
        } finally {
            deleteOrder(order);
        }
    }

    /** The positive control for TracesTabWithoutSpanSourceIT: with a span exporter wired, the tab lists as usual. */
    @Test
    void theTracesTabListsAsUsualWhenSpansArePossible() {
        openDashboard();
        dashboard.openTracesTab();

        assertThat(page.isVisible("#traces-bucket")).isTrue();
        assertThat(page.isVisible("#traces-unavailable")).isFalse();
    }

    @Test
    void clickingATraceOpensTheOverlayAndDeepLinks() {
        String traceId = openTracesTabWithATrace();

        dashboard.openListedTrace(traceId);

        assertThat(page.url()).endsWith("#traces/" + traceId);
    }

    /**
     * The row is a pointer shortcut to its open button: a click on the stats line, outside
     * every control, opens the same trace. The row stays a plain element, so the button
     * remains its one tab stop.
     */
    @Test
    void clickingAnywhereOnATraceRowOpensIt() {
        String traceId = openTracesTabWithATrace();
        Locator header = page.locator(Dashboard.traceItem(traceId) + " .pk-trace-item__header");

        assertThat(header.evaluate("header => getComputedStyle(header).cursor")).isEqualTo("pointer");
        assertThat(header.evaluate("header => [header, header.parentElement].map(el => el.tabIndex)"))
                .isEqualTo(List.of(-1, -1));

        header.locator(".pk-trace-item__time").click();

        overlay.awaitTrace(traceId);
        assertThat(page.url()).endsWith("#traces/" + traceId);
    }

    /**
     * A link inside the row keeps its click to itself. Were the row to open the trace as
     * well, the history would hold that trace under the link's target, and Back would land
     * on a trace the reader never asked for.
     */
    @Test
    void followingALinkInsideATraceRowDoesNotOpenTheTraceToo() {
        String traceId = seedAnErrorTrace();
        openDashboard();
        dashboard.openTracesTab();
        dashboard.awaitListedTrace(traceId);

        page.click(Dashboard.traceItem(traceId) + " .pk-trace-item__scheduler-link");
        page.waitForSelector("#scheduled-tasks-tab.active");
        page.goBack();

        assertThat(page.url()).endsWith("#traces");
    }

    /** A drag that selects text in the row ends in a click on it, which selects rather than opens. */
    @Test
    void selectingTextInATraceRowDoesNotOpenIt() {
        String traceId = openTracesTabWithATrace();
        BoundingBox time = page.locator(Dashboard.traceItem(traceId) + " .pk-trace-item__time")
                .boundingBox();
        double y = time.y + time.height / 2;

        page.mouse().move(time.x + 1, y);
        page.mouse().down();
        page.mouse().move(time.x + time.width - 1, y, new Mouse.MoveOptions().setSteps(5));
        page.mouse().up();

        assertThat(page.querySelector(TraceOverlay.HOST)).isNull();
        assertThat(page.url()).endsWith("#traces");
        assertThat((String) page.evaluate("() => String(document.getSelection())"))
                .isNotBlank();
    }

    @Test
    void closingTheOverlayCleansTheHash() {
        dashboard.openListedTrace(openTracesTabWithATrace());

        page.keyboard().press("Escape");
        overlay.awaitClosed();

        assertThat(page.url()).endsWith("#traces");
    }

    /**
     * context.setUrlParams (main.js's currentContext()) re-parses the hash at call time
     * rather than closing over a detail/subview snapshot taken at the tab's last render().
     * A snapshot goes stale: opening a trace (context.openTrace, which pushes the hash and
     * calls expandTraceById) and closing it (expandTraceById's onClose, which pushes the
     * bare "#traces" back) both write the hash with pushAppHash, which fires no hashchange
     * and re-renders no tab. So the snapshot would only pick up "detail = the open trace's
     * id" through some *other* render while the overlay is open - in real use, the 30s
     * auto-refresh cycle; here, a manual refresh click makes it deterministic. Closing the
     * overlay then clears the real hash back to plain "#traces" but leaves the snapshot
     * behind, and the very next filter change would replace the hash with the just-closed
     * trace's id still attached, silently reopening it on reload/share.
     */
    @Test
    void closingAnOverlayThenFilteringDoesNotResurrectTheClosedTrace() {
        dashboard.openListedTrace(openTracesTabWithATrace());

        // Forces a full renderData() cycle while the overlay is open, so a setUrlParams
        // closure taken at render time would pick up the open trace's id as "detail" -
        // the same thing a real 30s auto-refresh cycle would eventually do on its own.
        // A real pointer click on the button is unusable here: the full-screen overlay
        // intercepts it, so this invokes the button's own click handler directly instead.
        page.evaluate("() => document.getElementById('refresh-btn').click()");
        page.waitForFunction("() => !document.getElementById('refresh-icon').classList.contains('pk-spinning')");

        page.keyboard().press("Escape");
        overlay.awaitClosed();
        assertThat(page.url()).endsWith("#traces");

        page.click("#traces-bucket .pk-btn[data-bucket='errors']");
        page.waitForFunction("() => document.querySelector(\"#traces-bucket .pk-btn[data-bucket='errors']\")"
                + ".getAttribute('aria-pressed') === 'true'");

        assertThat(page.url()).endsWith("#traces?bucket=errors");
    }

    /**
     * The traces tab's own filter write-back has to respect an open overlay. With
     * "#traces?bucket=errors" active and a trace open on top of it, switching the overlay to
     * Logs and setting a level filter puts "#traces/<id>/logs?level=ERROR" in the address
     * bar - but the traces tab's panel is still ".active" underneath, so the 30s
     * auto-refresh (forced here via the refresh button, same pattern as
     * closingAnOverlayThenFilteringDoesNotResurrectTheClosedTrace above) re-renders it.
     * Seeing no bucket/type/op keys in the URL (level/q are the overlay's own), its
     * reconcileWithUrl would take the URL for stale and write its own {bucket: 'errors'}
     * back over the whole params slot, silently discarding the overlay's level filter from
     * the shareable URL. So both the seed direction (traces.js's reconcileWithUrl) and the
     * write direction (main.js's setUrlParams) treat a detail segment in the hash as "the
     * params slot belongs to the overlay - no-op".
     */
    @Test
    void autoRefreshOfTheTracesTabDoesNotClobberTheOpenOverlaysFilterParams() {
        String traceId = seedAnErrorTrace();
        openDashboard("#traces?bucket=errors", "#traces-bucket .pk-btn[data-bucket='errors'][aria-pressed='true']");
        dashboard.awaitListedTrace(traceId);

        dashboard.openListedTrace(traceId);
        overlay.openTab("logs");
        overlay.waitFor("#pk-log-level");
        page.waitForFunction("() => window.location.hash.includes('/logs')");

        overlay.evaluate("root => { const sel = root.querySelector('#pk-log-level'); sel.value = 'ERROR';"
                + " sel.dispatchEvent(new Event('change')); }");
        page.waitForFunction("() => window.location.hash.includes('level=ERROR')");

        // Forces a full renderData() cycle - the traces tab panel is still .active behind
        // the overlay, so this re-runs its reconcileWithUrl exactly as a real 30s
        // auto-refresh tick would while the overlay sits open on top of it.
        page.evaluate("() => document.getElementById('refresh-btn').click()");
        page.waitForFunction("() => !document.getElementById('refresh-icon').classList.contains('pk-spinning')");

        assertThat(page.url()).contains("level=ERROR");
        assertThat(page.url()).doesNotContain("bucket=errors");
    }

    /**
     * The trace-detail re-open guard asks the overlay what it shows (trace-detail.js's
     * shownTraceTarget) rather than keeping a private flag in main.js. A flag desyncs on two
     * hash-driven opens in a row - e.g. deep-linking from
     * one trace straight into another, or a Back/Forward step that lands on a different
     * trace: openTraceDetail's synchronous closeTraceDetail() call fires the *first*
     * trace's still-registered onClose callback, which would clear the flag before the
     * *second* traceId was even recorded, and the next hashchange landing back on the
     * (already open) second trace would then fail the "already open" check and tear the
     * overlay down to rebuild it for no reason - the exact flicker the guard exists to
     * prevent. The overlay's own record cannot desync: openTraceDetail clears the old one and
     * sets the new one in a single call, whichever entry point opened it.
     * <p>
     * Marks the host with a throwaway attribute right after switching traces, then
     * re-fires the very hashchange event Back/Forward (or a redundant navigation) would
     * produce for the trace already showing: a rebuilt overlay is a fresh DOM node and
     * loses the marker, while a guard that correctly recognizes the trace is already open
     * leaves the marked node untouched.
     */
    @Test
    void revisitingAnAlreadyOpenTraceAfterSwitchingDoesNotRebuildTheOverlay() {
        // two page loads, so two distinct traces of this test's own to switch between
        String firstTraceId = seedAnHttpTrace();
        String secondTraceId = openTracesTabWithATrace();
        assertThat(secondTraceId).isNotEqualTo(firstTraceId);

        // Deep-link straight to the first trace - main.js's own hash-driven
        // expandTraceById path, which is what registers the onClose callback that the
        // switch below fires early.
        page.evaluate("id => { window.location.hash = '#traces/' + id; }", firstTraceId);
        overlay.awaitTrace(firstTraceId);

        // Straight to a *different* trace by hash, without closing the first - the
        // sequence that desyncs a flag-based guard (see the javadoc above).
        page.evaluate("id => { window.location.hash = '#traces/' + id; }", secondTraceId);
        overlay.awaitTrace(secondTraceId);

        page.evaluate("() => { document.getElementById('peekaboot-trace-overlay').dataset.testMarker = 'stable'; }");

        // Re-fire the hashchange for the trace that's already open, without changing the
        // hash itself - what Back/Forward landing back on it produces.
        page.evaluate("() => window.dispatchEvent(new Event('hashchange'))");

        assertThat(page.getAttribute(TraceOverlay.HOST, "data-test-marker")).isEqualTo("stable");
    }

    /**
     * A tab switch inside the overlay rewrites the URL, and Back/Forward can land on that URL
     * again. The re-open guard has to count it as already showing, or it tears the overlay down
     * and loses the reader's place in it.
     */
    @Test
    void replayingTheUrlAnOverlayTabSwitchWroteDoesNotRebuildTheOverlay() {
        String traceId = seedAnHttpTrace();
        openTraceDeepLink(traceId);
        overlay.openTab("queries");
        page.waitForFunction("id => window.location.hash === '#traces/' + id + '/queries'", traceId);

        page.evaluate("() => { document.getElementById('peekaboot-trace-overlay').dataset.testMarker = 'stable'; }");
        page.evaluate("() => window.dispatchEvent(new Event('hashchange'))");

        assertThat(page.getAttribute(TraceOverlay.HOST, "data-test-marker")).isEqualTo("stable");
    }

    /**
     * What the README promises the {@code /orders} page shows: the deliberate N+1's queries
     * counted on the listed trace row, rendered as the shared query stat. The count is read
     * off the row, not off the API, because the row is what a reader judges the page by. Only
     * the orders present before and after the page count, as other classes seed and delete
     * their own orders meanwhile.
     */
    @Test
    void theOrdersPageTraceListsTheQueryCountOfItsNPlusOne() {
        List<CustomerOrder> seeded =
                Stream.generate(this::seedAnOrder).limit(N_PLUS_ONE_ORDERS).toList();
        try {
            Set<Long> ordersOnThePage = orderIds();
            page.navigate(baseUrl + "/orders");
            ordersOnThePage.retainAll(orderIds());
            int orders = ordersOnThePage.size();
            String traceId = toolbar.traceId();
            awaitTrace(traceId, ROOT_SPAN_EXPORTED);

            openDashboard();
            dashboard.openTracesTab();
            dashboard.awaitListedTrace(traceId);

            List<String> stats =
                    page.locator(Dashboard.traceItem(traceId) + " .pk-stat").allTextContents();
            String queryStat = stats.stream()
                    .filter(stat -> QUERY_STAT.matcher(stat).find())
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no stat reads '<n> queries': " + stats));
            Matcher queries = QUERY_STAT.matcher(queryStat);
            assertThat(queries.find())
                    .as("the row's query stat reads '<n> queries': %s", queryStat)
                    .isTrue();
            assertThat(parseGroupedInt(queries.group(1)))
                    .as(
                            "the N+1 runs one query for the list plus %d per order, over %d orders",
                            QUERIES_PER_ORDER, orders)
                    .isGreaterThanOrEqualTo(orders * QUERIES_PER_ORDER + 1);
        } finally {
            seeded.forEach(this::deleteOrder);
        }
    }

    /** A request that only logged an ERROR failed, so its row says so in the Errors bucket that lists it. */
    @Test
    void aTraceThatOnlyLoggedAnErrorShowsTheErrorBadge() {
        String traceId = traceIdOf(page.navigate(baseUrl + OutcomeFixtureController.ERROR_LOG_PATH));
        awaitListedTrace("bucket=errors", "trace => trace.traceId === '" + traceId + "'");

        openDashboard("#traces?bucket=errors", "#traces-bucket .pk-btn[data-bucket='errors'][aria-pressed='true']");
        dashboard.awaitListedTrace(traceId);

        // the stats line's "1 error" log badge shares the class
        assertThat(page.textContent(Dashboard.traceItem(traceId) + " .pk-trace-item__main-line .pk-badge--error"))
                .isEqualTo("ERROR");
    }

    /**
     * The Slow bucket, which no other UI test opens: the report endpoint sleeps its way past
     * the slow-trace threshold, so its own trace has to be there and not in the default view's
     * company by accident, wearing the SLOW badge the same rule gives it.
     */
    @Test
    void theSlowReportTraceIsListedInTheSlowBucket() {
        CustomerOrder order = seedAnOrder();
        try {
            String traceId = traceIdOf(page.navigate(baseUrl + "/api/orders/" + order.getId() + "/report"));
            awaitListedTrace("bucket=slow", "trace => trace.traceId === '" + traceId + "'");

            openDashboard("#traces?bucket=slow", "#traces-bucket .pk-btn[data-bucket='slow'][aria-pressed='true']");
            dashboard.awaitListedTrace(traceId);

            String rendered = page.locator(Dashboard.traceItem(traceId) + " .pk-trace-item__duration")
                    .textContent();
            assertThat(durationMsOf(rendered))
                    .as("a Slow-bucket row shows the duration that put it there: %s", rendered)
                    .isGreaterThanOrEqualTo(slowTraceThresholdMs());
            assertThat(page.textContent(Dashboard.traceItem(traceId) + " .pk-trace-item__main-line .pk-badge--warn"))
                    .isEqualTo("SLOW");
        } finally {
            deleteOrder(order);
        }
    }

    /**
     * The reverse of schedulerTracesLinkArrivesFiltered: a scheduled-job row links back to the
     * Scheduled Tasks tab. Deliberately unfiltered - the tab lists every task - so the
     * assertion is where it lands, not what it carries.
     */
    @Test
    void aScheduledJobRowLinksToTheScheduledTasksTab() {
        String traceId = seedAnErrorTrace();
        openDashboard();
        dashboard.openTracesTab();
        dashboard.awaitListedTrace(traceId);

        page.click(Dashboard.traceItem(traceId) + " .pk-trace-item__scheduler-link");

        page.waitForSelector("#scheduled-tasks-tab.active");
        assertThat(dashboard.selectedTab()).isEqualTo("scheduled-tasks");
    }

    /**
     * A trace past the max-spans-per-trace cap says so wherever it is shown: the store dropped
     * its oldest spans, so the counts beside the badge are incomplete and the reader has to be
     * told once in the listing and again in the overlay they opened from it. Written straight
     * to the store - no demo endpoint issues five hundred spans.
     */
    @Test
    void aTruncatedTraceSaysSoInTheListingAndInTheOverlay() {
        String traceId = TestSpans.newTraceId();
        // The children go in first: the store drops the oldest span past the cap, and the root
        // is what the listing and the overlay hang everything else from.
        for (int i = 0; i < tracingProperties.getMaxSpansPerTrace(); i++) {
            traceStore.addSpan(TestSpans.span(traceId, String.format("child%011x", i))
                    .parent("root")
                    .named("work")
                    .at(1, 1)
                    .build());
        }
        traceStore.addSpan(
                TraceShapes.httpRoot(traceId, "/truncated-fixture").at(0, 40).build());

        openDashboard();
        dashboard.openTracesTab();
        dashboard.awaitListedTrace(traceId);

        assertThat(page.textContent(Dashboard.traceItem(traceId) + " .pk-badge--warn"))
                .isEqualTo("TRUNCATED");
        assertThat(page.getAttribute(Dashboard.traceItem(traceId) + " .pk-badge--warn", "title"))
                .as("the badge says what the counts beside it are missing")
                .contains("max-spans-per-trace");

        dashboard.openListedTrace(traceId);

        assertThat(overlay.text(".pk-overlay__meta .pk-badge--warn")).isEqualTo("TRUNCATED");
    }

    /** Every request no controller matched shares the catch-all route, so only the path tells the rows apart. */
    @Test
    void aCatchAllRouteRowShowsTheRequestedPath() {
        String traceId = TestSpans.newTraceId();
        traceStore.addSpan(TraceShapes.httpRoot(traceId, "/no-such-page")
                .tag("http.route", "/**")
                .tag("http.response.status_code", "404")
                .build());
        probeTraceIds.add(traceId);

        openDashboard();
        dashboard.openTracesTab();
        dashboard.awaitListedTrace(traceId);

        assertThat(page.textContent(Dashboard.traceItem(traceId) + " .pk-trace-item__request-path"))
                .isEqualTo("/no-such-page");
    }

    /** A long route takes the row's room first, so on a phone the path that tells the rows apart must keep its share. */
    @Test
    void aLongCatchAllRouteLeavesTheRequestPathVisibleOnAPhone() {
        page.setViewportSize(375, 800);
        String traceId = TestSpans.newTraceId();
        traceStore.addSpan(TraceShapes.httpRoot(traceId, "/no-such-page")
                .tag("http.route", "/api/" + "x".repeat(115) + "/**")
                .tag("http.response.status_code", "404")
                .build());
        probeTraceIds.add(traceId);

        openDashboard();
        dashboard.openTracesTab();
        dashboard.awaitListedTrace(traceId);

        Object widths = page.evaluate("""
                selector => {
                    const item = document.querySelector(selector);
                    const line = item.querySelector('.pk-trace-item__main-line');
                    const path = item.querySelector('.pk-trace-item__request-path');
                    return {
                        requestPath: path.getBoundingClientRect().width,
                        requestPathNeeds: path.scrollWidth,
                        mainLine: line.getBoundingClientRect().width,
                        mainLineOverflow: line.scrollWidth - line.clientWidth,
                        rowOverflow: item.scrollWidth - item.clientWidth
                    };
                }
                """, Dashboard.traceItem(traceId));
        @SuppressWarnings("unchecked")
        Map<String, Number> measured = (Map<String, Number>) widths;
        assertThat(measured.get("requestPath").doubleValue())
                .as("painted width of the request path, measured %s", measured)
                .isGreaterThanOrEqualTo(Math.min(
                        0.4 * measured.get("mainLine").doubleValue(),
                        measured.get("requestPathNeeds").doubleValue()));
        assertThat(measured.get("mainLineOverflow").doubleValue()).isLessThanOrEqualTo(1);
        assertThat(measured.get("rowOverflow").doubleValue()).isLessThanOrEqualTo(1);
    }

    /** The row reads the root's label, with the method in upper case, and the raw name stays what the op filter sends. */
    @Test
    void aTraceRowShowsTheRootLabel() {
        CustomerOrder order = seedAnOrder();
        try {
            String traceId = traceIdOf(page.navigate(baseUrl + "/api/orders/" + order.getId() + "/report"));
            awaitTrace(traceId, ROOT_SPAN_EXPORTED);

            openDashboard();
            dashboard.openTracesTab();
            dashboard.awaitListedTrace(traceId);

            assertThat(page.textContent(Dashboard.traceItem(traceId) + " .pk-trace-item__path"))
                    .isEqualTo("http GET /api/orders/{id}/report");
        } finally {
            deleteOrder(order);
        }
    }

    @Test
    void aRoutedRowShowsNoSecondPath() {
        String traceId = TestSpans.newTraceId();
        traceStore.addSpan(TraceShapes.httpRoot(traceId, "/persons")
                .tag("http.route", "/persons")
                .tag("http.response.status_code", "200")
                .build());
        probeTraceIds.add(traceId);

        openDashboard();
        dashboard.openTracesTab();
        dashboard.awaitListedTrace(traceId);

        assertThat(page.locator(Dashboard.traceItem(traceId) + " .pk-trace-item__request-path")
                        .count())
                .isZero();
    }

    /**
     * From a second up a duration is a decimal figure. The row writes it in the dashboard's
     * locale, a switch rewrites it, and the header of the overlay opened from the row agrees.
     * Written straight to the store, as Redis upkeep like the paging probes: no demo endpoint
     * takes exactly a second and a half.
     */
    @Test
    void aTracesDurationIsWrittenInTheDashboardLocale() {
        String traceId = "duration-probe-" + UUID.randomUUID();
        traceStore.addSpan(TestSpans.span(traceId, "root")
                .named(traceId)
                .kind(Span.Kind.CLIENT)
                .at(0, 1500)
                .tag("db.system", "redis")
                .tag("db.operation", "PING")
                .build());
        probeTraceIds.add(traceId);
        openDashboard("#traces?op=" + traceId + "&excluded=none", Dashboard.traceItem(traceId));
        Locator duration = page.locator(Dashboard.traceItem(traceId) + " .pk-trace-item__duration");
        assertThat(duration.textContent()).isEqualTo("1.50s");

        page.selectOption("#locale-select", "de-DE");
        page.waitForCondition(() -> !"1.50s".equals(duration.textContent()));

        assertThat(duration.textContent()).isEqualTo("1,50s");
        dashboard.openListedTrace(traceId);
        assertThat(overlay.text(".pk-overlay__duration")).isEqualTo("1,50s");
    }
}
