package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.ColorScheme;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.integration.OrderFixtures;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * Exercises the real toolbar.js served by the running app in a real browser. Coverage comes
 * from real requests (a real DB-backed /persons request for query counts and controller name,
 * a real logged error for log counts, a real Server-Timing header for idle mode) rather than
 * stubbed fetch/setTimeout or mocked responses, per the project's no-mocking-in-e2e-tests
 * policy. Aborting a single, specific network request to
 * simulate a real fetch failure is not the same as mocking a fake response, so it is used for
 * the "pending" state test. The locale tests are proven on a real request's own span count
 * too, formatted with the real Intl of the locale under test rather than a rewritten count.
 */
class ToolbarIT extends PlaywrightTestBase {

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    /** The OS preference is the opposite of what is stored (see emulateOsColorScheme), or the light case proves nothing. */
    @Test
    void toolbarFollowsTheStoredLightPreference() {
        setStoredTheme("light");
        emulateOsColorScheme(ColorScheme.DARK);
        openPersonsPage();

        assertThat(toolbar.cssVar("--pk-bg")).isEqualTo("#ffffff");
    }

    @Test
    void toolbarFollowsTheStoredDarkPreference() {
        setStoredTheme("dark");
        emulateOsColorScheme(ColorScheme.LIGHT);
        openPersonsPage();

        assertThat(toolbar.cssVar("--pk-bg")).isEqualTo("#0d1117");
    }

    @Test
    void toolbarShowsMethodPathAndStatusForTheRequest() {
        openPersonsPage();
        toolbar.awaitStatus();

        String status = toolbar.text("#pk-status");
        String path = toolbar.text("#pk-path");

        assertThat(status).isEqualTo("200");
        assertThat(path).isEqualTo("/persons");
    }

    /**
     * The bar runs inside pages Peekaboot does not own, so it may add nothing at all to their
     * window. Diffed against a snapshot taken before any page script ran, rather than probing
     * one name a leak would have to be called.
     */
    @Test
    void toolbarDoesNotLeakGlobals() {
        page.addInitScript("window.__pkGlobalsBeforeToolbar = Object.keys(window);");
        openPersonsPage();
        toolbar.traceId();

        @SuppressWarnings("unchecked")
        List<String> added = (List<String>) page.evaluate("() => Object.keys(window)"
                + ".filter(key => key !== '__pkGlobalsBeforeToolbar'"
                + " && !window.__pkGlobalsBeforeToolbar.includes(key))");

        assertThat(added).isEmpty();
    }

    /**
     * The "open trace details" control is a real &lt;button&gt;: Enter must open the overlay
     * exactly like a mouse click, without any custom keydown handling (native button
     * activation dispatches a real click event that bubbles to the bar's listener).
     */
    @Test
    void theBarIsKeyboardOperableAndOpensTheOverlayOnEnter() {
        openPersonsPage();
        toolbar.traceId();

        toolbar.evaluate("root => root.querySelector('.pk-toolbar__open').focus()");
        page.keyboard().press("Enter");

        overlay.awaitOpened();
        assertThat(page.isVisible(TraceOverlay.HOST)).isTrue();
    }

    /**
     * The dashboard link is a sibling of the "open trace details" button (not its
     * descendant), so it stays independently focusable, and its own stopPropagation keeps
     * a click on it from also triggering the bar's action. A negative assertion right after
     * the click would pass trivially - opening the overlay is async (dynamic import + a
     * module fetch), so the element couldn't exist yet even if the guard were deleted. Wait
     * for a bounded *absence* instead (expecting a timeout), then prove the negative wasn't
     * vacuous by clicking the real open button on the same page and confirming it does work.
     */
    @Test
    void theDashboardLinkDoesNotTriggerTheBarsOwnAction() {
        openPersonsPage();

        boolean linkIsFocusable = (Boolean)
                toolbar.evaluate(
                        "root => { const a = root.querySelector('.pk-toolbar a'); a.focus(); return root.activeElement === a; }");
        assertThat(linkIsFocusable).isTrue();

        toolbar.click(".pk-toolbar a");

        overlay.assertNotOpenedWithin(Duration.ofSeconds(1), "the dashboard link must not open the overlay");

        // Not vacuous: the bar's own action still works on this same page.
        toolbar.traceId();
        toolbar.click(".pk-toolbar");
        overlay.awaitOpened();
        assertThat(page.isVisible(TraceOverlay.HOST)).isTrue();
    }

    /**
     * /persons runs a real JPA query and dispatches to a real controller method, so the trace's
     * summary (once the fetch ladder picks it up) carries a real query count and a real
     * controller name - no fetch stubbing needed. This also exercises the ladder's happy path
     * end to end: the query spans have not reached the store when the first attempt fires, so
     * this wait only succeeds if the later attempts run and re-render with what they find. The
     * persons lookup also logs its result inside its own span, so the same trace proves the bar
     * reads spans, queries and logs in the overlay's tab order.
     */
    @Test
    void toolbarShowsQueryCountAndControllerNameAfterTraceCompletes() {
        openPersonsPage();
        toolbar.awaitMetrics("quer", "log");

        String metrics = toolbar.text("#pk-metrics");
        assertThat(metrics).contains("1 query");
        assertThat(toolbar.text("#pk-controller")).contains("PersonController.persons");

        Matcher spans = Pattern.compile("\\d[\\d,]* spans?").matcher(metrics);
        Matcher queries = Pattern.compile("1 query").matcher(metrics);
        Matcher logs = Pattern.compile("\\d[\\d,]* logs?").matcher(metrics);
        assertThat(spans.find()).as("a span count: %s", metrics).isTrue();
        assertThat(queries.find()).as("a query count: %s", metrics).isTrue();
        assertThat(logs.find()).as("a log count: %s", metrics).isTrue();
        assertThat(spans.start()).as("spans before queries: %s", metrics).isLessThan(queries.start());
        assertThat(queries.start()).as("queries before logs: %s", metrics).isLessThan(logs.start());
    }

    /**
     * /persons?error=true logs a real ERROR from inside the request, so the trace's log summary
     * carries a real error count once the toolbar's poll picks it up.
     */
    @Test
    void toolbarShowsErrorLogCountWhenRequestLogsAnError() {
        page.navigate(baseUrl + "/persons?error=true");
        toolbar.awaitMetrics("err");

        assertThat(toolbar.text("#pk-metrics")).contains("1 err");
    }

    /**
     * The dashboard's stored locale groups the bar's own counts and travels with it into
     * the overlay it opens - storage.js's readLocaleSetting() is the one thing both
     * surfaces read (not watched like the theme; see storage.js). Proven on the real span
     * count a real /persons request produces, formatted with the very locale under test
     * ('ar-EG-u-nu-arab', whose Arabic-Indic digits differ from the browser's en-US ones
     * however small the count is) - checked live with Intl in the page rather than
     * hard-coded, so this does not depend on how many spans the request happens to produce.
     */
    @Test
    void toolbarAndItsOverlayGroupCountsInTheDashboardsStoredLocale() {
        page.addInitScript("localStorage.setItem('peekaboot-locale', 'ar-EG-u-nu-arab')");

        openPersonsPage();
        String traceId = toolbar.traceId();
        JsonNode trace = awaitTrace(traceId, ROOT_SPAN_EXPORTED);
        toolbar.awaitMetrics("span");

        String expectedSpans = localeFormatted(
                trace.path("summary").path("counts").path("spans").asInt(), "ar-EG-u-nu-arab");
        assertThat(toolbar.text("#pk-metrics")).containsPattern(Pattern.quote(expectedSpans) + " spans?");

        toolbar.openOverlay();
        overlay.waitFor(".pk-tab[data-tab=\"spans\"] .pk-tab__count");
        assertThat(overlay.text(".pk-tab[data-tab=\"spans\"] .pk-tab__count")).isEqualTo(expectedSpans);
    }

    /**
     * A stale, non-BCP-47 stored tag (an old build's underscore-separated 'en_US') must not
     * blank the bar: storage.js's readLocaleSetting() rejects it before it ever reaches
     * toLocaleString, so the browser's own locale (en-US, pinned by newContextOptions())
     * applies instead - proven by the real span count still rendering, grouped in en-US,
     * rather than the bar getting stuck on "loading" or throwing.
     */
    @Test
    void toolbarFallsBackToTheBrowserLocaleWhenTheStoredTagIsInvalid() {
        page.addInitScript("localStorage.setItem('peekaboot-locale', 'en_US')");

        openPersonsPage();
        String traceId = toolbar.traceId();
        JsonNode trace = awaitTrace(traceId, ROOT_SPAN_EXPORTED);
        toolbar.awaitMetrics("span");

        String expectedSpans = localeFormatted(
                trace.path("summary").path("counts").path("spans").asInt(), "en-US");
        assertThat(toolbar.text("#pk-metrics")).containsPattern(Pattern.quote(expectedSpans) + " spans?");
    }

    /**
     * Aborting the specific trace request is a real network failure (Chromium's real
     * net stack refusing the request), not a fabricated response - the bar must still render the
     * pending state instead of leaving "loading" up forever. Pending is deliberately withheld
     * until the last of the four attempts has failed, which lands at 4.75s, so the wait is given
     * room beyond that rather than racing it.
     */
    @Test
    void toolbarShowsPendingWhenTheTraceRequestFails() {
        page.route("**/api/traces/*", route -> route.abort());

        openPersonsPage();

        toolbar.waitUntil("root => root.querySelector('#pk-metrics .pk-toolbar__pending') !== null");

        // the stat line's own words, so a screen reader reads counts rather than emoji names
        assertThat(toolbar.evaluate("root => Array.from(root.querySelectorAll('#pk-metrics .pk-toolbar__pending'),"
                        + " stat => stat.textContent)"))
                .isEqualTo(List.of("? spans", "? queries", "? logs"));
        assertThat(toolbar.text("#pk-metrics")).doesNotContainPattern("\\p{So}");
    }

    /**
     * Regular pages must not wrap window.fetch at all - only idle mode (Swagger UI) does.
     * window.fetch is captured via addInitScript so it runs before any page script, toolbar.js
     * included.
     */
    @Test
    void toolbarDoesNotWrapFetchInRegularMode() {
        page.addInitScript("window.__pkOriginalFetch = window.fetch;");
        openPersonsPage();

        assertThat(page.evaluate("() => window.fetch === window.__pkOriginalFetch"))
                .isEqualTo(true);
    }

    /**
     * openOverlay()'s dynamic import of trace-detail.js can reject (404, offline, a host
     * page's CSP blocking the module) - toolbar.js runs inside pages Peekaboot does not
     * own, so an unhandled rejection there would surface as *that host's* error on any
     * page wired to Sentry/Datadog/etc. Aborting the module request is a real network
     * failure (Chromium's real net stack refusing it), not a fabricated response, and
     * makes the dynamic import deterministically reject. The click handler must catch it
     * (a console.warn, no pageerror) and the bar must remain usable afterwards.
     *
     * A failed dynamic import of the same URL is cached by the browser's module map, so
     * clicking again with the request still blocked - rather than unroute()-ing and
     * expecting a real reopen - is the reliable way to prove the bar is not stuck: a
     * second click must still reach the handler and log its own warning, not silently
     * do nothing (which a broken listener - e.g. one that removed itself, or got wedged
     * on the first rejection - would).
     */
    @Test
    void openOverlayImportFailureIsCaughtAndLeavesTheBarUsable() {
        List<String> pageErrors = new ArrayList<>();
        page.onPageError(pageErrors::add);
        page.route("**/trace-detail/trace-detail.js", route -> route.abort());

        openPersonsPage();
        toolbar.traceId();

        // waitForConsoleMessage blocks until the warning fires (or times out), giving
        // positive proof the rejection was handled rather than merely not-yet-observed.
        page.waitForConsoleMessage(
                new Page.WaitForConsoleMessageOptions()
                        .setPredicate(msg -> msg.type().equals("warning")),
                () -> toolbar.click(".pk-toolbar"));

        assertThat(pageErrors).isEmpty();
        assertThat(page.isVisible(TraceOverlay.HOST)).isFalse();

        // Not stuck: a second click (still blocked) must still reach the handler and
        // produce its own warning, rather than the listener having wedged or detached
        // itself after the first rejection.
        page.waitForConsoleMessage(
                new Page.WaitForConsoleMessageOptions()
                        .setPredicate(msg -> msg.type().equals("warning")),
                () -> toolbar.click(".pk-toolbar"));

        assertThat(pageErrors).isEmpty();
        assertThat(page.isVisible(TraceOverlay.HOST)).isFalse();
    }

    /**
     * Idle mode (Swagger UI) wraps window.fetch and, on a real fetch to a real endpoint,
     * picks the trace id up from the response's real Server-Timing header - proving the
     * interceptor is wired to the module-local loadTrace rather than a dropped global. The
     * id has to be the fetched request's own: a bar tracking any other trace would show one
     * too.
     */
    @Test
    void idleModeInterceptsFetchAndPicksUpTraceIdFromServerTiming() {
        page.addInitScript("window.__pkOriginalFetch = window.fetch;");
        page.navigate(baseUrl + "/swagger-ui/index.html");
        page.waitForSelector("#peekaboot-toolbar-host");

        assertThat(page.evaluate("() => window.fetch === window.__pkOriginalFetch"))
                .isEqualTo(false);

        String fetchedTraceId = traceIdOf(page.waitForResponse(
                response -> response.url().endsWith("/api/person/all"),
                () -> page.evaluate("() => fetch('/api/person/all')")));

        assertThat(toolbar.traceId()).isEqualTo(fetchedTraceId);
    }

    /** A static page leaves no trace of its own, so its bar idles like Swagger UI's and follows the page's fetches. */
    @Test
    void aStaticPageGetsTheIdleBar() {
        page.addInitScript("window.__pkOriginalFetch = window.fetch;");
        page.navigate(baseUrl + "/fixtures/static-page.html");
        page.waitForSelector("#peekaboot-toolbar-host[data-pk-ready='true']");

        assertThat(page.evaluate("() => window.fetch === window.__pkOriginalFetch"))
                .isEqualTo(false);

        String fetchedTraceId = traceIdOf(page.waitForResponse(
                response -> response.url().endsWith("/api/person/all"),
                () -> page.evaluate("() => fetch('/api/person/all')")));

        assertThat(toolbar.traceId()).isEqualTo(fetchedTraceId);
    }

    /**
     * A static file the page fetches leaves no trace, so its answer names none and the idle bar
     * stays untracked. The page's own static script makes the call once the bar wraps fetch.
     */
    @Test
    void aStaticFileThePageFetchesLeavesTheIdleBarUntracked() {
        page.addInitScript("window.__pkOriginalFetch = window.fetch;");
        page.navigate(baseUrl + "/fixtures/fetching-page.html");
        page.waitForSelector("#peekaboot-toolbar-host[data-pk-ready='true']");
        assertThat(page.evaluate("() => window.fetch === window.__pkOriginalFetch"))
                .as("the idle bar wraps fetch")
                .isEqualTo(false);

        assertThat(page.evaluate("() => window.fetchStaticAsset()")).isEqualTo(200);

        assertThat(toolbar.evaluate("root => root.querySelector('#pk-trace').textContent.trim()"))
                .isEqualTo("-");
    }

    /**
     * The bar wraps the host page's fetch, so the host has to get back the very promise the
     * fetch below the bar returned. A promise derived from it would settle a tick later and
     * carry whatever the bar's own reading threw. The init script is that fetch below the bar.
     */
    @Test
    void theHostGetsItsOwnFetchPromiseBack() {
        page.addInitScript("{ const nativeFetch = window.fetch;"
                + " window.fetch = function() { return (window.__pkNative = nativeFetch.apply(this, arguments)); }; }");
        openSwaggerUi();

        assertThat(page.evaluate("async () => { const promise = fetch('/api/person/all');"
                        + " const same = promise === window.__pkNative; await promise; return same; }"))
                .isEqualTo(true);
    }

    /**
     * Without its status pill the bar cannot show the request and throws while it tries. The
     * host's fetch still answers, and the bar says what happened in a warning of its own. The
     * warning is waited for: it is the proof that the bar's reading did throw.
     */
    @Test
    void aThrowInTheBarsOwnWorkDoesNotRejectTheHostsFetch() {
        openSwaggerUi();
        toolbar.evaluate("root => root.getElementById('pk-status').remove()");

        page.waitForConsoleMessage(
                new Page.WaitForConsoleMessageOptions()
                        .setPredicate(msg -> msg.text().startsWith("Peekaboot: could not read a response")),
                () -> assertThat(page.evaluate("async () => (await fetch('/api/person/all')).status"))
                        .isEqualTo(200));
    }

    /**
     * A fetch the host sees fail and handles is rejected once, for the host. The bar's own
     * branch of that promise must not reject a second time with nobody listening. Rejections
     * are reported in the order they happened, so the probe rejected after the fetch arrives
     * last, and waiting for it leaves no earlier one unreported. A macrotask is too short a
     * wait: Chromium and Firefox report a rejection after the timer. Nothing listens on port 1.
     */
    @Test
    void aHostFetchThatFailsRaisesNoSecondRejection() {
        openSwaggerUi();

        assertThat(page.evaluate("async () => {"
                        + " const rejections = [];"
                        + " const probeSeen = new Promise(resolve => window.addEventListener('unhandledrejection', event => {"
                        + "   event.preventDefault();"
                        + "   rejections.push(String(event.reason));"
                        + "   if (event.reason === 'probe') resolve();"
                        + " }));"
                        + " const outcome = await fetch('http://127.0.0.1:1/').catch(() => 'failed');"
                        + " Promise.reject('probe');"
                        + " await probeSeen;"
                        + " return [outcome, ...rejections];"
                        + " }"))
                .isEqualTo(List.of("failed", "probe"));
    }

    /**
     * The bar colours a trace's duration by its SLOW reason, as the list and the overlay header
     * do. The report sleeps past the default one-second slow-trace threshold, and Swagger UI's
     * idle bar picks up its trace from the fetch. ToolbarConfiguredThresholdsIT holds the
     * opposite case.
     */
    @Test
    void theBarColoursASlowTracesDuration() {
        CustomerOrder order = OrderFixtures.seedOrder(orderRepository, orderLineRepository, 1L, "WIDGET-SLOW-BAR");
        try {
            openSwaggerUi();
            page.evaluate("id => fetch('/api/orders/' + id + '/report')", String.valueOf(order.getId()));
            toolbar.awaitMetrics("span");

            @SuppressWarnings("unchecked")
            List<String> classes = (List<String>) toolbar.evaluate(
                    "root => Array.from(root.querySelector('#pk-metrics .pk-stat__duration').classList)");
            assertThat(classes).containsExactly("pk-stat__duration", "pk-duration--slow");
        } finally {
            OrderFixtures.deleteOrder(orderRepository, orderLineRepository, order);
        }
    }

    /**
     * A trace of over a second shows a decimal figure. The bar writes it in the dashboard's
     * stored locale and hands that locale to the overlay it opens. The report is the slow
     * request of {@link #theBarColoursASlowTracesDuration}.
     */
    @Test
    void theBarAndItsOverlayWriteTheDurationInTheDashboardsStoredLocale() {
        page.addInitScript("localStorage.setItem('peekaboot-locale', 'de-DE')");
        CustomerOrder order = OrderFixtures.seedOrder(orderRepository, orderLineRepository, 1L, "WIDGET-SLOW-LOCALE");
        try {
            openSwaggerUi();
            page.evaluate("id => fetch('/api/orders/' + id + '/report')", String.valueOf(order.getId()));
            toolbar.awaitMetrics("span");

            assertThat(toolbar.text("#pk-metrics .pk-stat__duration")).matches("\\d+,\\d{2}s");
            toolbar.openOverlay();
            assertThat(overlay.text(".pk-overlay__duration")).matches("\\d+,\\d{2}s");
        } finally {
            OrderFixtures.deleteOrder(orderRepository, orderLineRepository, order);
        }
    }

    /**
     * The bar lives inside pages Peekaboot does not own, and rem resolves against the
     * host document's root font size - the common html{font-size:62.5%} reset would
     * shrink a rem-scaled bar to 7.5px. The :host block in tokens.css pins the type scale
     * in px for the shadow roots, so the bar reads the same on every host.
     */
    @Test
    void toolbarTypeScaleDoesNotFollowTheHostPagesRootFontSize() {
        openPersonsPage();
        toolbar.awaitStatus();
        page.addStyleTag(new Page.AddStyleTagOptions().setContent("html { font-size: 62.5%; }"));

        assertThat(toolbar.evaluate("root => getComputedStyle(root.querySelector('.pk-toolbar')).fontSize"))
                .isEqualTo("12px");
        assertThat(toolbar.evaluate("root => getComputedStyle(root.querySelector('#pk-status')).fontSize"))
                .isEqualTo("12px");
    }

    /**
     * On a phone-sized viewport the bar wraps instead of pushing its content past the
     * right edge - a bar that overflows takes the host page's horizontal scroll with it.
     */
    @Test
    void toolbarWrapsInsteadOfOverflowingANarrowViewport() {
        page.setViewportSize(375, 667);
        openPersonsPage();
        toolbar.awaitMetrics("quer");

        Boolean everythingFits = (Boolean) toolbar.evaluate("root => {"
                + "const bar = root.querySelector('.pk-toolbar');"
                + "return bar.scrollWidth <= bar.clientWidth"
                + "  && [...bar.querySelectorAll('*')].every(el => el.getBoundingClientRect().right <= 375.5);"
                + "}");
        assertThat(everythingFits)
                .as("no part of the bar reaches past the 375px viewport")
                .isTrue();
    }

    /**
     * At 480px and below the bar is one row of status, method, path and duration, however
     * long the path; the controller and trace id stay one tap away in the overlay.
     */
    @ParameterizedTest
    @ValueSource(ints = {360, 390, 414, 480})
    void toolbarStaysOneCompactRowOnAPhone(int width) {
        page.setViewportSize(1280, 800);
        openPersonsPage();
        toolbar.awaitMetrics("quer");
        double desktopHeight = barHeight();

        page.setViewportSize(width, 800);

        assertThat(barHeight())
                .as("a phone bar is no taller than the desktop bar")
                .isLessThanOrEqualTo(desktopHeight + 1);
        assertThat(everythingFitsWithin(width))
                .as("nothing reaches past the viewport")
                .isTrue();
        assertThat(isDisplayed("#pk-status")).isTrue();
        assertThat(isDisplayed("#pk-path")).isTrue();
        assertThat(isDisplayed("#pk-metrics .pk-stat__duration")).isTrue();
        assertThat(isDisplayed("#pk-trace")).isFalse();
        assertThat(isDisplayed("#pk-controller")).isFalse();

        toolbar.evaluate("root => { root.querySelector('#pk-path').textContent = '/' + 'x'.repeat(199); }");

        assertThat(barHeight()).as("a 200-character path does not wrap the bar").isLessThanOrEqualTo(desktopHeight + 1);
        assertThat(everythingFitsWithin(width))
                .as("a 200-character path stays inside the viewport")
                .isTrue();
    }

    /**
     * Between the phone block and a desktop the bar keeps its stats in two rows at most. Up to 600
     * px the trace id leaves the bar for the overlay, then it is cut off (see below).
     */
    @ParameterizedTest
    @ValueSource(ints = {481, 600, 601, 650, 700, 768, 800, 801, 900})
    void toolbarStaysCompactBetweenPhoneAndDesktop(int width) {
        page.setViewportSize(1280, 800);
        openPersonsPage();
        toolbar.awaitMetrics("quer");
        double desktopHeight = barHeight();

        page.setViewportSize(width, 800);

        // Two rows plus half a row of headroom: another font's metrics move a row by a few pixels.
        assertThat(barHeight())
                .as("the bar at %d px stays within two rows of the desktop bar", width)
                .isLessThanOrEqualTo(2.5 * desktopHeight);
        assertThat(everythingFitsWithin(width))
                .as("nothing reaches past the viewport")
                .isTrue();
    }

    /**
     * Above the width where the stats need the whole bar, up to the width where a full id fits
     * beside them, the id stays on the bar, painted cut off with an ellipsis, and still copies
     * the full id.
     */
    @ParameterizedTest
    @ValueSource(ints = {601, 700, 800})
    void theTraceIdIsCutOffNotDroppedAboveTheTabletBreakpoint(int width) {
        page.setViewportSize(width, 800);
        openPersonsPage();
        toolbar.awaitMetrics("quer");
        String traceId = toolbar.traceId();

        assertThat(isDisplayed("#pk-trace"))
                .as("the id is on the bar at %d px", width)
                .isTrue();
        assertThat(toolbar.evaluate("root => {"
                        + "const value = root.querySelector('#pk-trace .pk-copy__value');"
                        + "const trace = root.querySelector('#pk-trace').getBoundingClientRect();"
                        + "return { cutOff: value.scrollWidth > value.clientWidth,"
                        + "  ellipsis: getComputedStyle(value).textOverflow,"
                        + "  insideTrace: value.getBoundingClientRect().right <= trace.right + 0.5,"
                        + "  copies: root.querySelector('#pk-trace .pk-copy').dataset.pkCopy };"
                        + "}"))
                .as("the painted id at %d px", width)
                .isEqualTo(Map.of("cutOff", true, "ellipsis", "ellipsis", "insideTrace", true, "copies", traceId));
    }

    /** A desktop bar paints the whole trace id, as 1.6.0 did. */
    @ParameterizedTest
    @ValueSource(ints = {801, 1280})
    void aDesktopBarShowsTheWholeTraceId(int width) {
        page.setViewportSize(width, 800);
        openPersonsPage();
        toolbar.awaitMetrics("quer");
        String traceId = toolbar.traceId();

        assertThat(toolbar.evaluate("root => {"
                        + "const value = root.querySelector('#pk-trace .pk-copy__value');"
                        + "return { cutOff: value.scrollWidth > value.clientWidth, text: value.textContent };"
                        + "}"))
                .as("the painted id at %d px", width)
                .isEqualTo(Map.of("cutOff", false, "text", traceId));
    }

    /**
     * The pending stats are three "? noun" placeholders. The phone block shows only the first
     * metric, which left a lone "? spans" beside the duration that never came.
     */
    @Test
    void aPendingPhoneBarShowsNoPlaceholderCount() {
        page.route("**/api/traces/*", route -> route.abort());
        page.setViewportSize(390, 800);

        openPersonsPage();
        toolbar.waitUntil("root => root.querySelector('#pk-metrics .pk-toolbar__pending') !== null");

        assertThat(toolbar.evaluate("root => [...root.querySelectorAll('.pk-toolbar *')]"
                        + ".filter(el => getComputedStyle(el).display !== 'none'"
                        + " && el.getBoundingClientRect().width > 0"
                        + " && /^\\?/.test(el.textContent.trim())).map(el => el.textContent.trim())"))
                .as("no displayed element starts with a placeholder count")
                .isEqualTo(List.of());
    }

    private double barHeight() {
        return ((Number) toolbar.evaluate("root => root.querySelector('.pk-toolbar').getBoundingClientRect().height"))
                .doubleValue();
    }

    private boolean everythingFitsWithin(int width) {
        return (Boolean) toolbar.evaluate("root => {"
                + "const bar = root.querySelector('.pk-toolbar');"
                + "return bar.scrollWidth <= bar.clientWidth"
                + "  && [...bar.querySelectorAll('*')].every(el => el.getBoundingClientRect().right <= " + width
                + " + 0.5);"
                + "}");
    }

    private boolean isDisplayed(String selector) {
        return (Boolean) toolbar.evaluate("root => { const el = root.querySelector('" + selector + "');"
                + "return el !== null && getComputedStyle(el).display !== 'none'; }");
    }

    /** Swagger UI has no request of its own, so its bar starts idle and wraps fetch. */
    private void openSwaggerUi() {
        page.navigate(baseUrl + "/swagger-ui/index.html");
        page.waitForSelector("#peekaboot-toolbar-host[data-pk-ready='true']");
    }
}
