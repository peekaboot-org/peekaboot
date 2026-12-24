package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.impl.TargetClosedError;
import com.microsoft.playwright.options.ColorScheme;
import com.microsoft.playwright.options.WaitForSelectorState;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.extension.TestWatcher;
import org.peekaboot.backend.tracing.tags.AsyncTaskMarker;
import org.peekaboot.testingapp.TestingAppTest;
import org.peekaboot.testingapp.integration.ServerTiming;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@TestingAppTest
abstract class PlaywrightTestBase {

    private static final Logger log = LoggerFactory.getLogger(PlaywrightTestBase.class);

    /**
     * A JS predicate on the trace JSON: the request's own root span has reached the store. The
     * JS twin of {@code TraceApiClient.ROOT_SPAN_EXPORTED}, whose Javadoc says why that proves
     * the whole trace has.
     */
    protected static final String ROOT_SPAN_EXPORTED = "trace => trace.summary.rootActionType === 'HTTP_REQUEST'";

    /** A JS predicate on the trace JSON: some span in the tree is the async entry span the decorator raises. */
    protected static final String ASYNC_SPAN_CAPTURED =
            "trace => { const hasAsyncSpan = span => !span ? false : span.name === '"
                    + AsyncTaskMarker.CONTEXTUAL_NAME
                    + "' || (span.children || []).some(hasAsyncSpan); return hasAsyncSpan(trace.data.rootSpan); }";

    /** A JS predicate on the trace JSON: the trace carries an ERROR log. */
    protected static final String ERROR_LOGGED = "trace => (trace.data.logs || []).some(log => log.level === 'ERROR')";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int API_TIMEOUT_MS = 15_000;
    private static final int API_POLL_INTERVAL_MS = 100;

    /**
     * One browser per worker thread, launched on first use. Playwright's Java objects are
     * confined to the thread that created them, and test classes run concurrently (one
     * worker per class; methods stay on the class's thread), so each worker owns a whole
     * Playwright instance. Isolation between tests comes from the per-test context, not
     * the browser, and JUnit has no per-JVM {@code @AfterAll}, so the matching closes
     * hang off JVM shutdown instead.
     */
    private static final List<Playwright> STARTED_PLAYWRIGHTS = new CopyOnWriteArrayList<>();

    /** Playwright engine every worker launches; {@code peekaboot.it.browser} selects it. */
    private static final String BROWSER = System.getProperty("peekaboot.it.browser", "chromium");

    private static final ThreadLocal<Browser> WORKER_BROWSER = ThreadLocal.withInitial(() -> {
        Playwright playwright = Playwright.create();
        STARTED_PLAYWRIGHTS.add(playwright);
        return engine(playwright).launch(new BrowserType.LaunchOptions().setHeadless(true));
    });

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(PlaywrightTestBase::closeBrowsers, "playwright-close"));
    }

    @LocalServerPort
    protected int port;

    protected Page page;
    protected Toolbar toolbar;
    protected TraceOverlay overlay;
    protected Dashboard dashboard;
    protected String baseUrl;

    private final List<String> browserSignals = new CopyOnWriteArrayList<>();
    private volatile boolean tearingDown;

    /**
     * Prints what {@link #captureBrowserSignals()} collected, for a failing test only - a green
     * run has nothing to explain. A TestWatcher runs after {@link #closePage()}, which is why
     * the signals are buffered rather than printed as they arrive.
     */
    @RegisterExtension
    final TestWatcher browserSignalReport = new TestWatcher() {
        @Override
        public void testFailed(ExtensionContext context, Throwable cause) {
            if (!browserSignals.isEmpty()) {
                System.out.println("[browser] " + String.join("\n[browser] ", browserSignals));
            }
        }
    };

    protected static Browser browser() {
        return WORKER_BROWSER.get();
    }

    protected static boolean isChromium() {
        return "chromium".equals(BROWSER);
    }

    /** An unknown value fails here rather than falling back, which would retest Chromium unnoticed. */
    private static BrowserType engine(Playwright playwright) {
        return switch (BROWSER) {
            case "chromium" -> playwright.chromium();
            case "firefox" -> playwright.firefox();
            case "webkit" -> playwright.webkit();
            default ->
                throw new IllegalArgumentException(
                        "peekaboot.it.browser=" + BROWSER + " is not one of chromium, firefox, webkit");
        };
    }

    private static void closeBrowsers() {
        for (Playwright playwright : STARTED_PLAYWRIGHTS) {
            try {
                playwright.close();
            } catch (RuntimeException e) {
                // The JVM is exiting and the driver process dies with it; a close that trips
                // over that shutdown must not spray a stack trace into otherwise-green output.
                log.warn(
                        "swallowed {} closing Playwright at JVM shutdown: {}",
                        e.getClass().getSimpleName(),
                        e.getMessage());
            }
        }
    }

    @BeforeEach
    void openPage() {
        baseUrl = "http://localhost:" + port;
        usePage(browserContextPage());
    }

    /** Binds the page objects to {@code newPage}; a tool that swaps pages mid-run rebinds them the same way. */
    protected void usePage(Page newPage) {
        page = newPage;
        toolbar = new Toolbar(page);
        overlay = new TraceOverlay(page);
        dashboard = new Dashboard(page);
    }

    /** The servlet context path the application is mounted under; the root unless a subclass says otherwise. */
    protected String contextPath() {
        return "";
    }

    /**
     * Opt-in for tests whose subject fails invisibly - a swallowed script error leaves the
     * page mute in test output - so every browser-side signal is collected and printed when
     * the test fails, the only way to see what headless Chromium actually did on a CI runner.
     */
    protected void captureBrowserSignals() {
        page.onConsoleMessage(msg -> recordBrowserSignal("console." + msg.type() + ": " + msg.text()));
        page.onPageError(error -> recordBrowserSignal("pageerror: " + error));
        page.onRequestFailed(
                request -> recordBrowserSignal("requestfailed: " + request.url() + " -> " + request.failure()));
        page.onResponse(response -> {
            if (response.status() >= 400) {
                recordBrowserSignal("http" + response.status() + ": " + response.url());
            }
        });
    }

    /**
     * What the teardown itself provokes - the navigation to {@code about:blank} aborting the
     * Insights tab's EventSource, say - is not the test's doing and is not recorded.
     */
    private void recordBrowserSignal(String signal) {
        if (!tearingDown) {
            browserSignals.add(signal);
        }
    }

    /** Overridable so a subclass can fix the viewport without changing every test's context. */
    protected Page browserContextPage() {
        return browser().newContext(newContextOptions()).newPage();
    }

    /**
     * Base options every context needs; overriders of {@link #browserContextPage()} should
     * chain onto this. Pins the browser locale: on a POSIX-locale host (CI runners, LANG=C)
     * headless Chromium reports navigator.language as the invalid BCP-47 tag "en-US@posix",
     * which blows up any Intl constructor - uPlot's module-scope
     * Intl.NumberFormat(navigator.language) then kills the whole chart library.
     */
    protected static Browser.NewContextOptions newContextOptions() {
        return new Browser.NewContextOptions().setLocale("en-US");
    }

    @AfterEach
    void closePage() {
        tearingDown = true;
        if (page != null) {
            try {
                // Ends everything the page still has in flight - the toolbar's fetch ladder
                // (it polls /api/traces/{id} for up to 4.75s after load), the
                // Insights tab's EventSource, half-finished fetches - deterministically and
                // in milliseconds, where waiting for the network to go idle cost up to its
                // full 2s timeout on any page with a poller.
                page.navigate("about:blank");
            } catch (PlaywrightException e) {
                // teardown must never fail a passing test
                log.warn(
                        "swallowed {} navigating away during teardown: {}",
                        e.getClass().getSimpleName(),
                        e.getMessage());
            }
            try {
                page.context().close();
            } catch (TargetClosedError e) {
                // Kept although about:blank should have stopped every request producer: a
                // scheduled poll firing while close() is in flight makes Playwright sync
                // route-interception patterns against a target that is already gone. The
                // context is closing either way - that is this call's whole goal - so a race
                // in Playwright's own bookkeeping on the way there is not a real failure.
                log.warn("swallowed TargetClosedError closing browser context during teardown: {}", e.getMessage());
            }
        }
    }

    protected void openDashboard() {
        openDashboard("", "#build-info > *");
    }

    /**
     * Opens the dashboard at {@code hash} and waits for the render it lands on.
     * {@code readySelector} is the positive proof of that render on whichever tab the hash
     * names: #loading is the app's own readiness signal, hidden only after fetchData() ->
     * renderData(), but it also hides on the failure path.
     */
    protected void openDashboard(String hash, String readySelector) {
        page.navigate(dashboardUrl(hash));
        page.waitForSelector("#loading", new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN));
        page.waitForSelector(readySelector + ", #error:not(.hidden)");
        if (page.isVisible("#error")) {
            throw new IllegalStateException("dashboard failed to load: " + page.textContent("#error .message"));
        }
        Fonts.awaitReady(page);
    }

    /**
     * Refreshes the dashboard through the Refresh button's own handler, which leaves focus where
     * it is, and returns once the page has handled the answer to {@code urlGlob}: its body has
     * finished and one more task has run.
     */
    protected void refreshLeavingFocusInPlace(String urlGlob) {
        Response answer = page.waitForResponse(
                urlGlob, () -> page.evaluate("() => document.getElementById('refresh-btn').click()"));
        String failure = answer.finished();
        if (failure != null) {
            throw new IllegalStateException("the refresh's answer to " + urlGlob + " failed: " + failure);
        }
        page.evaluate("() => new Promise(resolve => setTimeout(resolve))");
    }

    /** The dashboard's address, for a test that navigates there itself: one that catches the page mid-boot, say. */
    protected String dashboardUrl() {
        return dashboardUrl("");
    }

    /** {@link #dashboardUrl()} at {@code hash} ({@code "#traces?bucket=slow"}, say). */
    protected String dashboardUrl(String hash) {
        return baseUrl + contextPath() + "/peekaboot/ui/dashboard/index.html" + hash;
    }

    /** Deep-links the dashboard to {@code traceId}'s overlay and waits until the overlay open is that trace's. */
    protected Response openTraceDeepLink(String traceId) {
        return openTraceDeepLink(traceId, "");
    }

    /** {@link #openTraceDeepLink(String)} on {@code subview}: {@code "/logs?level=ERROR"}, say. */
    protected Response openTraceDeepLink(String traceId, String subview) {
        Response navigation = page.navigate(dashboardUrl("#traces/" + traceId + subview));
        overlay.awaitTrace(traceId);
        return navigation;
    }

    protected void openPersonsPage() {
        page.navigate(baseUrl + contextPath() + "/persons");
        // data-pk-ready rather than the host alone: toolbar.js stamps it and registers the
        // bundled faces in one task, so the wait below cannot land between the two and read a
        // font set that has not been asked for anything yet.
        page.waitForSelector("#peekaboot-toolbar-host[data-pk-ready='true']");
        Fonts.awaitReady(page);
    }

    /**
     * Imports {@code /peekaboot/ui/<path>} into the blank fixture page as {@code m} and
     * returns what {@code expression} evaluates to, awaited if it is a promise. In the
     * expression, {@code load(path)} imports another module the same way. The expression is
     * spliced into the function source rather than eval'd, so a host page's CSP cannot
     * refuse it and a failure names its line.
     */
    protected Object importModule(String path, String expression) {
        return importModule(path, expression, null);
    }

    /** {@link #importModule(String, String)} with {@code arg} in scope of the expression. */
    protected Object importModule(String path, String expression, Object arg) {
        openBlankFixture();
        return importModuleIntoOpenPage(path, expression, arg);
    }

    /** {@link #importModule(String, String, Object)} into the page already open, for a module that needs its fonts or styles. */
    protected Object importModuleIntoOpenPage(String path, String expression, Object arg) {
        return page.evaluate(
                "async ([ui, path, arg]) => { const load = module => import(ui + module);"
                        + " const m = await load(path); return await (" + expression + "); }",
                Arrays.asList(contextPath() + "/peekaboot/ui/", path, arg));
    }

    /** {@link #importModule(String, String)} on {@code shared/<sharedModule>}. */
    protected Object evalModule(String sharedModule, String expression) {
        return importModule("shared/" + sharedModule, expression);
    }

    /** Serves the real response for {@code urlGlob} with a Content-Security-Policy header added, its body untouched. */
    protected void serveWithCsp(String urlGlob, String policy) {
        page.route(urlGlob, route -> {
            APIResponse response = route.fetch();
            Map<String, String> headers = new HashMap<>(response.headers());
            headers.put("content-security-policy", policy);
            route.fulfill(new Route.FulfillOptions().setResponse(response).setHeaders(headers));
        });
    }

    /** Serves every insights answer with its {@code runtime} node changed by {@code rewrite}. */
    protected void serveRuntimeRewrittenBy(Consumer<ObjectNode> rewrite) {
        serveInsightsRewrittenBy(insights -> rewrite.accept((ObjectNode) insights.path("runtime")));
    }

    /** Serves every insights answer changed by {@code rewrite}. */
    protected void serveInsightsRewrittenBy(Consumer<ObjectNode> rewrite) {
        serveJsonRewrittenBy("**/peekaboot/api/actuator/all/insights**", rewrite);
    }

    /** Serves every JSON answer for {@code urlGlob} changed by {@code rewrite}. */
    protected void serveJsonRewrittenBy(String urlGlob, Consumer<ObjectNode> rewrite) {
        page.route(urlGlob, route -> {
            APIResponse response = route.fetch();
            ObjectNode answer = (ObjectNode) readJson(response.text());
            rewrite.accept(answer);
            route.fulfill(new Route.FulfillOptions().setResponse(response).setBody(answer.toString()));
        });
    }

    /**
     * Records every Content-Security-Policy violation of the documents this page loads from
     * here on, as the violated directive followed by what was blocked. The event is composed,
     * so a violation inside a shadow root reaches the document too.
     */
    protected void collectPolicyViolations() {
        page.addInitScript("window.__policyViolations = [];"
                + "document.addEventListener('securitypolicyviolation',"
                + " e => window.__policyViolations.push(e.violatedDirective + ' ' + e.blockedURI));");
    }

    /** What {@link #collectPolicyViolations()} has recorded for the current document. */
    protected List<String> policyViolations() {
        List<?> violations = (List<?>) page.evaluate("() => window.__policyViolations");
        return violations.stream().map(String.class::cast).toList();
    }

    /**
     * Hands every request for {@code urlGlob} to {@code interception} until the returned action
     * runs, and lets every later one through, with the route installed for the whole test.
     * Unrouting instead can remove the page's last route, which switches request interception
     * off, and a request the page starts at that moment can stall with its document never
     * firing load.
     */
    protected Runnable interceptUntilReleased(String urlGlob, Consumer<Route> interception) {
        AtomicBoolean released = new AtomicBoolean();
        page.route(urlGlob, route -> {
            if (released.get()) {
                route.resume();
            } else {
                interception.accept(route);
            }
        });
        return () -> released.set(true);
    }

    /**
     * Holds the first request for {@code urlGlob} at its route and lets every later one
     * through, over {@link #interceptUntilReleased} and so with the route kept for the test.
     */
    protected ParkedRequest parkFirst(String urlGlob) {
        ParkedRequest parked = new ParkedRequest(page);
        interceptFirst(urlGlob, parked::park);
        return parked;
    }

    /** Aborts the first request for {@code urlGlob}, a real network failure, and lets every later one through. */
    protected void loseFirst(String urlGlob) {
        interceptFirst(urlGlob, Route::abort);
    }

    private void interceptFirst(String urlGlob, Consumer<Route> interception) {
        AtomicReference<Runnable> release = new AtomicReference<>();
        release.set(interceptUntilReleased(urlGlob, route -> {
            release.get().run();
            interception.accept(route);
        }));
    }

    /**
     * Emulates the OS colour-scheme preference. Headless Chromium's own default is light,
     * so a test of "the stored preference wins" sets the OS to the opposite of what it
     * stored, or it passes with the preference ignored entirely.
     */
    protected void emulateOsColorScheme(ColorScheme scheme) {
        page.emulateMedia(new Page.EmulateMediaOptions().setColorScheme(scheme));
    }

    /**
     * Loads the page that logs one ERROR line, and returns its trace id once the overlay's own
     * endpoint serves that trace with its root span and the log. The toolbar publishes its trace
     * id from the server-rendered blob before it has fetched anything, and the overlay fetches its
     * trace once and never refreshes, so a caller that opened the Logs tab on that signal alone
     * could render a tab with nothing left to bring the rows in.
     */
    protected String openPageThatLogsAnError() {
        page.navigate(baseUrl + contextPath() + "/persons?error=true");
        String traceId = toolbar.traceId();
        awaitTrace(traceId, "trace => (" + ROOT_SPAN_EXPORTED + ")(trace) && (" + ERROR_LOGGED + ")(trace)");
        return traceId;
    }

    /**
     * Fires the endpoint {@code AsyncTraceCaptureIT} uses to dispatch {@code @Async}
     * enrichment under the request's own trace, and returns that trace's id read off the
     * response's Server-Timing header - the endpoint answers plain text with no toolbar to
     * read a trace id from.
     */
    protected String triggerOrderEnrichment() {
        return traceIdOf(page.navigate(baseUrl + contextPath() + "/orders/enrich"));
    }

    /** The trace id a response names in its Server-Timing header, for an endpoint with no toolbar to read it from. */
    protected static String traceIdOf(Response response) {
        return ServerTiming.traceId(response.headerValue("Server-Timing"));
    }

    /**
     * Asserts that the page's {@code via} parameter names the trace of the POST to {@code path}
     * that redirected here, and returns that trace id. The redirect's own Server-Timing cannot
     * say: Playwright's WebKit hands over redirect responses stripped to Date and Location.
     */
    protected String assertViaNamesThePostTo(String path) {
        String via = UriComponentsBuilder.fromUriString(page.url())
                .build()
                .getQueryParams()
                .getFirst("via");
        JsonNode request = awaitTrace(via, ROOT_SPAN_EXPORTED).path("summary").path("request");

        assertThat(request.path("method").asString())
                .as("method of the via trace")
                .isEqualTo("POST");
        assertThat(request.path("path").asString()).as("path of the via trace").isEqualTo(path);
        assertThat(request.path("statusCode").asInt())
                .as("status of the via trace")
                .isEqualTo(302);
        return via;
    }

    /**
     * Polls the trace's own endpoint, the one the overlay and the toolbar read, until
     * {@code jsPredicate} (a JS function of the trace JSON) holds, and returns the trace as
     * served at that moment. A 404 counts as "not yet": the endpoint answers nothing until the
     * first span is exported. The predicate is the assertion's precondition, so a test asserts
     * on what it waited for rather than on whatever had arrived.
     */
    protected JsonNode awaitTrace(String traceId, String jsPredicate) {
        return awaitJson(
                contextPath() + "/peekaboot/api/traces/" + traceId,
                "trace => (" + jsPredicate + ")(trace) ? trace : null",
                "trace " + traceId + " never satisfied " + jsPredicate);
    }

    /**
     * Polls the listing endpoint with {@code query} until a listed trace's summary satisfies
     * {@code jsPredicate}, and returns that trace's id. The listing is shared with every class
     * running against this application, so the predicate names the caller's own trace (its
     * {@code rootOperation}, say) rather than accepting whichever is listed first.
     */
    protected String awaitListedTrace(String query, String jsPredicate) {
        return awaitJson(
                        contextPath() + "/peekaboot/api/traces?" + query,
                        "listing => (listing.traces || []).map(row => row.summary).find(" + jsPredicate + ")",
                        "no listed trace for '" + query + "' satisfied " + jsPredicate)
                .path("traceId")
                .asString();
    }

    /**
     * Polls a JSON endpoint from the page until {@code jsSelect} (a JS function of the parsed
     * body) returns something truthy, and hands that value back. Runs as one in-page loop
     * rather than a Java-side one, so a single fetch serves both the check and the returned
     * value. The page has to be on the application's origin for the fetch, so a page that is
     * not (a fresh context, say) is pointed at the blank fixture first.
     */
    protected JsonNode awaitJson(String path, String jsSelect, String failure) {
        return awaitJson(path, jsSelect, failure, API_TIMEOUT_MS);
    }

    protected static JsonNode readJson(String json) {
        return JSON.readTree(json);
    }

    protected JsonNode awaitJson(String path, String jsSelect, String failure, int timeoutMs) {
        if (!page.url().startsWith(baseUrl)) {
            openBlankFixture();
        }
        String json = (String) page.evaluate(
                "async ([url, failure, timeoutMs, pollIntervalMs]) => {"
                        + " const select = (" + jsSelect + ");"
                        + " const deadline = Date.now() + timeoutMs;"
                        + " let last = null;"
                        + " while (Date.now() < deadline) {"
                        + "  const response = await fetch(url);"
                        + "  if (response.ok) {"
                        + "   const body = await response.json();"
                        + "   const value = select(body);"
                        + "   if (value) return JSON.stringify(value);"
                        + "   last = body;"
                        + "  }"
                        + "  await new Promise(resolve => setTimeout(resolve, pollIntervalMs));"
                        + " }"
                        + " throw new Error(failure + ' within ' + timeoutMs + 'ms; last body: ' + JSON.stringify(last));"
                        + "}",
                List.of(path, failure, timeoutMs, API_POLL_INTERVAL_MS));
        return readJson(json);
    }

    /**
     * The blank same-origin fixture page, for module imports and API polls that need no
     * surface. Its status is asserted because a 404 whitelabel page hosts an {@code import()}
     * or a {@code fetch()} just as well as the fixture does.
     */
    protected void openBlankFixture() {
        String url = baseUrl + contextPath() + "/peekaboot/ui/pk-blank.html";
        if (!page.url().equals(url)) {
            int status = page.navigate(url).status();
            if (status != 200) {
                throw new AssertionError("GET " + url + " answered " + status);
            }
        }
    }

    /**
     * Resolved value of a CSS custom property on the first match of {@code selector}.
     * Throws if the property does not resolve to a value, since an empty string is
     * indistinguishable from "both sides of a comparison are missing the token".
     */
    protected String cssVar(String selector, String property) {
        String value = (String) page.locator(selector)
                .first()
                .evaluate("(el, prop) => getComputedStyle(el).getPropertyValue(prop).trim()", property);
        if (value.isEmpty()) {
            throw new AssertionError("CSS property '" + property + "' does not resolve on '" + selector + "'");
        }
        return value;
    }

    /**
     * The resolved value of custom property {@code property} against {@code root} - the
     * document ({@code hostSelector} null) or a shadow host's shadow root ({@code hostSelector}
     * the host's own selector on the page) - in the browser's computed rgb() form. Resolved on
     * a throwaway probe rather than an existing element, so no element's own rules can shadow it.
     */
    protected String resolvedVar(String hostSelector, String property) {
        return (String) page.evaluate("""
                ([hostSelector, prop]) => {
                    const root = hostSelector ? document.querySelector(hostSelector).shadowRoot : document;
                    const probe = document.createElement('div');
                    probe.style.backgroundColor = `var(${prop})`;
                    (root.body || root).appendChild(probe);
                    const resolved = getComputedStyle(probe).backgroundColor;
                    probe.remove();
                    return resolved;
                }
                """, Arrays.asList(hostSelector, property));
    }

    /**
     * {@code count.toLocaleString(locale)}, evaluated live in the page rather than hard-coded -
     * the browser's own Intl decides the exact digits and grouping.
     */
    protected String localeFormatted(int count, String locale) {
        return (String)
                page.evaluate("([count, locale]) => count.toLocaleString(locale)", Arrays.asList(count, locale));
    }

    /**
     * The meter group headers under {@code scope} whose type badge does not fit its column: the
     * name clipped inside the badge, or the badge painted past its column onto the unit cell.
     */
    @SuppressWarnings("unchecked")
    protected List<String> meterTypeBadgesOutsideTheirColumn(String scope) {
        return (List<String>) page.evaluate("""
                scope => [...document.querySelectorAll(scope + ' .pk-group__meta')].flatMap(meta => {
                    const badge = meta.querySelector('.pk-badge');
                    const unit = meta.querySelector('.pk-metric__unit');
                    const name = meta.parentElement.querySelector('.pk-group__name').textContent;
                    const problems = [];
                    if (badge.scrollWidth > badge.clientWidth) problems.push('clipped');
                    if (badge.getBoundingClientRect().right > unit.getBoundingClientRect().left) {
                        problems.push('over the unit');
                    }
                    return problems.length ? [name + ': ' + badge.textContent + ' ' + problems.join(', ')] : [];
                })
                """, scope);
    }

    /**
     * Seeds the shared theme preference before any Peekaboot script runs.
     * Note: {@code addInitScript} re-runs on every navigation of this page, not just the
     * first — a test that toggles the theme and then reloads will see the seeded value
     * reapplied, not the toggled one.
     */
    protected void setStoredTheme(String theme) {
        page.addInitScript("localStorage.setItem('peekaboot-theme', '" + theme + "');");
    }

    /**
     * Puts an ordinary HTTP_REQUEST trace in the store by loading the page under the dev
     * toolbar, and returns its id once the store serves it. Nothing else guarantees a trace:
     * the failing scheduled jobs run once at startup, whether or not the tracer was ready to
     * capture them, so a test waiting for a listed trace would otherwise depend on the
     * tests that happened to run before it.
     */
    protected String seedAnHttpTrace() {
        openPersonsPage();
        String traceId = toolbar.traceId();
        awaitTrace(traceId, ROOT_SPAN_EXPORTED);
        return traceId;
    }

    /** Opens the Traces tab with the caller's own {@link #seedAnHttpTrace() HTTP trace} listed, and returns that trace's id. */
    protected String openTracesTabWithATrace() {
        String traceId = seedAnHttpTrace();
        openDashboard();
        dashboard.openTracesTab();
        dashboard.awaitListedTrace(traceId);
        return traceId;
    }

    /** A count as format.js groups it (e.g. "1,234"), stripped of its group separators before parsing. */
    protected static int parseGroupedInt(String grouped) {
        return Integer.parseInt(grouped.replaceAll("[.,]", ""));
    }
}
