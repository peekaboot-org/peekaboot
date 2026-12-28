package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.TimeoutError;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.event.RequestCompletedEvent;
import org.peekaboot.backend.tracing.store.TraceBucket;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Proves Peekaboot follows the context path on both sides. The toolbar the filter injects
 * loads its script, its stylesheets and its trace data from under {@code /app/peekaboot}; the
 * dashboard, served from there too, reaches its API and opens its overlay without
 * configuration; and the dashboard's own requests are still recognised as Peekaboot's despite
 * the context path in front of them, so they are neither given a toolbar nor captured as
 * traces.
 */
class ContextPathToolbarIT extends ContextPathTestBase {

    private static final String SQL_STUDIO_LINK = ".pk-sql__actions a";

    private static final String NETWORK_CHANGED = "net::ERR_NETWORK_CHANGED";

    private static final String ABORTED = "net::ERR_ABORTED";

    @Autowired
    private TraceStore traceStore;

    private final List<String> failedPeekabootResponses = new CopyOnWriteArrayList<>();

    private final List<Request> failedRequests = new CopyOnWriteArrayList<>();

    private final List<String> pageErrors = new CopyOnWriteArrayList<>();

    @BeforeEach
    void watchPeekabootRequests() {
        // A dropped request in the toolbar's own graph leaves the bar mute and this class
        // waiting out its timeout, so the browser's side of that failure has to be printable.
        captureBrowserSignals();
        page.onResponse(response -> {
            if (response.status() >= 400 && response.url().contains("/peekaboot/")) {
                failedPeekabootResponses.add(response.status() + " " + response.url());
            }
        });
        page.onRequestFailed(request -> {
            // Not ERR_NETWORK_CHANGED: that is the browser dropping everything in flight
            // because the host's network configuration changed, and says nothing about the
            // context path (see docs/TESTING.md, "Requests the browser loses").
            if (request.url().contains("/peekaboot/") && !NETWORK_CHANGED.equals(request.failure())) {
                failedRequests.add(request);
            }
        });
        page.onPageError(pageErrors::add);
    }

    @Test
    void theToolbarLoadsItsScriptStylesAndTraceDataFromBehindTheContextPath() {
        openPersonsPage();
        awaitQueryCountOnTheBar();

        String scriptSrc = (String) page.evaluate(
                "() => document.querySelector('script[src$=\"/ui/toolbar/toolbar.js\"]').getAttribute('src')");
        assertThat(scriptSrc).isEqualTo("/app/peekaboot/ui/toolbar/toolbar.js");
        assertThat(failedPeekabootRequests()).isEmpty();
        assertThat(pageErrors).isEmpty();
    }

    /** The overlay's module and stylesheets are addressed from the base path the data blob carries. */
    @Test
    void theOverlayOpenedFromTheToolbarLoadsFromBehindTheContextPath() {
        openPersonsPage();
        awaitQueryCountOnTheBar();

        toolbar.openOverlay();
        overlay.waitFor(".pk-tab");

        assertThat(failedPeekabootRequests()).isEmpty();
        assertThat(pageErrors).isEmpty();
    }

    /** The one link that leads from an application page into the dashboard with an address of its own. */
    @Test
    void aQueryOpensInSqlStudioBehindTheContextPath() {
        openPersonsPage();
        awaitQueryCountOnTheBar();
        toolbar.openOverlay();
        overlay.openTab("queries");
        overlay.waitFor(SQL_STUDIO_LINK);

        Page opened = page.context().waitForPage(() -> overlay.click(SQL_STUDIO_LINK));
        opened.waitForSelector(SqlStudioPage.NOTE + ":text('Opened from a trace')");

        assertThat(opened.url()).startsWith(baseUrl + CONTEXT_PATH + "/peekaboot/");
        assertThat(opened.inputValue(SqlStudioPage.EDITOR)).containsIgnoringCase("person");
    }

    /**
     * The dashboard is served from under the context path and must find its API there without
     * being told; and its own calls must not be mistaken for application requests, which is
     * what would happen if the exclusion matched on the raw, prefixed request URI.
     */
    @Test
    void theDashboardLoadsBehindTheContextPathAndIsNotTreatedAsAHostPage() {
        // A real application request first, so the "nothing of Peekaboot's was captured"
        // assertion below is made against a store that demonstrably captures.
        openPersonsPage();

        openDashboard();

        assertThat(page.locator("#peekaboot-toolbar-host").count()).isZero();
        assertThat(failedPeekabootRequests()).isEmpty();
        assertThat(pageErrors).isEmpty();
        List<String> capturedPaths = capturedRequestPaths();
        assertThat(capturedPaths).contains(CONTEXT_PATH + "/persons");
        assertThat(capturedPaths).noneMatch(path -> path.startsWith(CONTEXT_PATH + "/peekaboot/"));
    }

    /** The dashboard opens the overlay without naming a base path; the derived default has to be the prefixed one. */
    @Test
    void theOverlayOpenedFromTheDashboardLoadsFromBehindTheContextPath() {
        openPersonsPage();
        awaitQueryCountOnTheBar();
        String traceId = toolbar.traceId();

        // the hash lands on the Traces tab, so its list - not the Overview's build info - is
        // the proof that the dashboard rendered
        openDashboard("#traces/" + traceId, "#traces-list .pk-trace-item");
        overlay.waitFor(".pk-tab");

        assertThat(failedPeekabootRequests()).isEmpty();
        assertThat(pageErrors).isEmpty();
    }

    /**
     * Idle mode ignores Swagger UI's own calls by path prefix; behind a context path those
     * calls carry the prefix too. A bounded absence (expecting the timeout) proves the
     * api-docs call was ignored, and the application call right after proves the negative
     * was not vacuous.
     */
    @Test
    void idleModeIgnoresSwaggersOwnCallsBehindTheContextPath() {
        page.navigate(baseUrl + CONTEXT_PATH + "/swagger-ui/index.html");
        page.waitForSelector("#peekaboot-toolbar-host[data-pk-ready='true']");

        // evaluate() awaits the promise: the response, Server-Timing header and all, is in
        // before the absence check starts, and nothing is left in flight for teardown to cut off
        page.evaluate("() => fetch('" + CONTEXT_PATH + "/v3/api-docs').then(r => r.text())");
        assertThatThrownBy(() -> toolbar.awaitTraceTracked(1000)).isInstanceOf(TimeoutError.class);

        page.evaluate("() => fetch('" + CONTEXT_PATH + "/api/person/all').then(r => r.text())");
        toolbar.awaitTraceTracked(10000);

        assertThat(pageErrors).isEmpty();
    }

    /**
     * Every Peekaboot resource the page asked for and did not get - a 404 here is the bug this
     * class exists for. An abort from a document the page has since left is the test's own
     * navigation cutting off the toolbar's poll for late spans, not a missing resource. That is
     * only decidable after the navigation, as the frame still reports the old URL when the abort
     * is raised.
     */
    private List<String> failedPeekabootRequests() {
        String currentDocument = page.url().replaceFirst("#.*", "");
        List<String> failed = new ArrayList<>(failedPeekabootResponses);
        for (Request request : failedRequests) {
            boolean cutOffByNavigation = ABORTED.equals(request.failure())
                    && !currentDocument.equals(request.headers().get("referer"));
            if (!cutOffByNavigation) {
                failed.add("failed " + request.url() + ": " + request.failure());
            }
        }
        return failed;
    }

    /** A query count can only come from /app/peekaboot/api/traces/{id}, and only once the trace is stored. */
    private void awaitQueryCountOnTheBar() {
        toolbar.awaitMetrics("quer");
    }

    private List<String> capturedRequestPaths() {
        return traceStore.getTraces(TraceBucket.ALL, Integer.MAX_VALUE).stream()
                .map(listed -> listed.bundle().request())
                .filter(Objects::nonNull)
                .map(RequestCompletedEvent::path)
                .toList();
    }
}
