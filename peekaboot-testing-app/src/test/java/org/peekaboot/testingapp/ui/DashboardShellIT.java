package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.ColorScheme;
import com.microsoft.playwright.options.WaitForSelectorState;
import com.microsoft.playwright.options.WaitUntilState;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class DashboardShellIT extends PlaywrightTestBase {

    /**
     * Collects the requests the main frame makes for a new document, which is how these tests
     * count reloads. Load events miss one: boot-recovery.js reloads from inside the first
     * document's load handler, and Playwright then sometimes never reports that document's
     * load. A hash write requests
     * nothing, so it does not count, and neither does the {@code about:blank} a fresh context
     * starts on.
     */
    private List<String> recordDocumentRequests() {
        List<String> documents = new ArrayList<>();
        page.onRequest(request -> {
            if (request.isNavigationRequest() && request.frame().parentFrame() == null) {
                documents.add(request.url());
            }
        });
        return documents;
    }

    /**
     * The dashboard is the one Peekaboot surface a user reaches without already knowing the
     * project, so it carries the single link out to the documentation site. It opens in a new
     * tab because the dashboard holds live auto-refreshing state that navigating away discards.
     */
    @Test
    void footerLinksToTheDocumentationSite() {
        openDashboard();

        Locator docs = page.locator(".pk-footer a");

        assertThat(docs.textContent()).isEqualTo("Documentation");
        assertThat(docs.getAttribute("href")).isEqualTo("https://www.peekaboot.org/docs/");
        assertThat(docs.getAttribute("target")).isEqualTo("_blank");
        assertThat(docs.getAttribute("rel")).contains("noopener");
    }

    /**
     * --pk-primary-text, never --pk-primary: the fill green measures 2.61:1 as text (see
     * peekaboot-frontend/README.md). The underline is not decoration either - without it
     * colour alone would mark the link, which WCAG 1.4.1 does not allow.
     */
    @Test
    void documentationLinkIsDrawnInTheOnBackgroundGreenAndUnderlined() {
        setStoredTheme("light");
        openDashboard();

        assertThat(cssVar(".pk-footer a", "color")).isEqualTo("rgb(68, 119, 24)");
        assertThat(cssVar(".pk-footer a", "text-decoration-line")).isEqualTo("underline");
    }

    @Test
    void dashboardRendersHeaderAndDefaultTab() {
        openDashboard();

        assertThat(page.textContent("h1")).isEqualTo("peekaboot");
        // openDashboard() guarantees data has arrived, so this proves a real render
        // (the artifact name from build-info.properties), not just an empty container.
        assertThat(page.textContent("#build-info")).contains("peekaboot-testing-app");
    }

    /** The glyph is all a reader has to tell a paused dashboard from a running one. */
    @Test
    void thePauseButtonShowsPlayWhilePausedAndPauseAgainAfter() {
        openDashboard();
        assertThat(page.textContent("#pause-icon")).isEqualTo("\u275a\u275a");

        page.click("#pause-btn");
        assertThat(page.textContent("#pause-icon")).isEqualTo("\u25b6");

        page.click("#pause-btn");
        assertThat(page.textContent("#pause-icon")).isEqualTo("\u275a\u275a");
    }

    /**
     * The header is a neutral --pk-bg surface, so the wordmark takes --pk-text-strong
     * rather than an on-fill ink - a bare `color: white` on a --pk-primary slab scores only
     * 2.53:1 in dark theme.
     * Pinning the literal resolved colour (matching LogsTabIT's contrast
     * regression test) catches a revert to any hardcoded colour, which "looks right" in
     * one theme and would pass every other test here.
     *
     * Both tests deliberately set the stored preference to the opposite of the emulated
     * OS scheme, so they also prove the stored theme still wins over prefers-color-scheme.
     */
    @Test
    void headerTextIsContrastTunedInLightTheme() {
        setStoredTheme("light");
        emulateOsColorScheme(ColorScheme.DARK);
        openDashboard();

        assertThat(cssVar("h1", "color")).isEqualTo("rgb(17, 24, 39)");
    }

    @Test
    void headerTextIsContrastTunedInDarkTheme() {
        setStoredTheme("dark");
        emulateOsColorScheme(ColorScheme.LIGHT);
        openDashboard();

        assertThat(cssVar("h1", "color")).isEqualTo("rgb(240, 246, 252)");
    }

    /**
     * The mark's magnifier is a dark slate that measures 1.4:1 on the dark theme's
     * --pk-bg, so the header swaps to a light-magnifier variant of the artwork. Nothing
     * about that swap is visible to the other tests - a broken selector or a renamed file
     * would silently leave the dark theme showing an all-but-invisible logo - so assert
     * the resolved background-image directly. Split per theme rather than toggling within
     * one test: setStoredTheme() stacks an init script that re-runs on every navigation.
     */
    @Test
    void headerLogoUsesTheFullColourMarkInLightTheme() {
        setStoredTheme("light");
        openDashboard();

        assertThat(cssVar(".pk-header__logo", "background-image"))
                .contains("logo-mark.png")
                .doesNotContain("logo-mark-dark.png");
    }

    @Test
    void headerLogoUsesTheLightMagnifierMarkInDarkTheme() {
        setStoredTheme("dark");
        openDashboard();

        assertThat(cssVar(".pk-header__logo", "background-image")).contains("logo-mark-dark.png");
    }

    /**
     * The Insights stream reconnects on its own, and the reconnect re-snapshots every
     * loaded level. That resync is the one path that exists for an application that was
     * just restarting - exactly when a level request can still fail - so a failed
     * snapshot must be caught and logged, never escape as an unhandled rejection.
     *
     * <p>Both failures are real refusals by Chromium's network stack, not stubbed
     * responses: the stream's first connection is refused so that EventSource schedules
     * a reconnect of its own, and once the tab has loaded its level the data endpoint is
     * refused too, so the resync the reconnect triggers has to fail.
     */
    // Firefox closes an EventSource whose first connection was refused instead of reconnecting,
    // so the resync this test provokes never happens there.
    @Tag("chromium-only")
    @Test
    void insightsResyncFailureIsCaughtRatherThanEscapingAsAPageError() {
        List<String> pageErrors = new ArrayList<>();
        page.onPageError(pageErrors::add);
        page.route("**/api/insights/stream", route -> route.abort());

        openDashboard();
        dashboard.openTab("insights");
        page.waitForSelector("#insights-panels .pk-insight-panel[data-panel-id='cpu'] canvas");
        page.route("**/api/insights/data*", route -> route.abort());

        page.waitForConsoleMessage(
                new Page.WaitForConsoleMessageOptions()
                        .setPredicate(msg ->
                                msg.type().equals("warning") && msg.text().contains("resync"))
                        .setTimeout(15_000),
                () -> page.unroute("**/api/insights/stream"));

        assertThat(pageErrors).isEmpty();
    }

    /**
     * No build step means main.js is one module script over a graph of forty-odd separate
     * fetches, and losing any one of them leaves the graph unevaluated: nothing hides the
     * loading placeholder and nothing raises the banner, so the page sits on the spinner for
     * good. Chromium drops every request in flight with ERR_NETWORK_CHANGED whenever the
     * host's network configuration changes - a container taking a veth interface up or down
     * is enough - so this is a transient a page meets with nothing broken, and one reload
     * fetches the whole graph again. Here the module never arrives, so the reload cannot help
     * and the reader has to be told. Two documents is also where a reload loop would show, and
     * this is the cheapest place to guard against one.
     */
    @Test
    void aScriptThatNeverArrivesRaisesTheBannerAfterTheReloadFailsToo() {
        List<String> documents = recordDocumentRequests();
        page.route("**/peekaboot/ui/dashboard/tabs/meters.js", route -> route.abort());

        page.navigate(dashboardUrl());

        page.waitForSelector("#error:not(.hidden)");
        page.waitForLoadState();
        assertThat(page.textContent("#error .message")).contains("could not start");
        assertThat(page.isVisible("#loading")).isFalse();
        assertThat(documents).as("the one reload, and no loop after it").hasSize(2);
    }

    /**
     * The transient itself: one module lost on the first attempt and served on the next. The
     * dashboard reloads itself out of it, which is what keeps every entry point covered - the
     * deep-link tests navigate to the page directly rather than through openDashboard().
     * Two document requests where this test asked for one is the reload. Requests rather than
     * navigations: a hash write is a navigation too, so counting those would turn red on the
     * day any boot path writes one.
     */
    @Test
    void theDashboardReloadsItselfWhenAScriptIsLostOnTheFirstTry() {
        List<String> documents = recordDocumentRequests();
        loseFirst("**/peekaboot/ui/dashboard/tabs/meters.js");

        page.navigate(dashboardUrl());
        // The first document reaches the load state on its own even though meters.js was
        // lost, so waiting only on that races the reload. The second document is what this
        // test is about.
        page.waitForCondition(() -> documents.size() == 2);
        page.waitForSelector("#build-info > *");
        page.waitForLoadState();

        assertThat(page.textContent("#build-info")).contains("peekaboot-testing-app");
        assertThat(documents).hasSize(2);
    }

    /**
     * A reload the browser fails or cancels leaves the first document in place, still on the
     * spinner the recovery exists to get the reader off. Linux WebKit does this to about one
     * reload in a hundred on its own; here the reload's request for the page is lost every time.
     */
    @Test
    void aReloadThatNeverNavigatesRaisesTheBanner() {
        List<String> documents = recordDocumentRequests();
        loseFirst("**/peekaboot/ui/dashboard/tabs/meters.js");
        AtomicInteger pageRequests = new AtomicInteger();
        page.route("**/peekaboot/ui/dashboard/index.html", route -> {
            if (pageRequests.incrementAndGet() == 2) {
                // Cancelled leaves the document in place on all three engines; for a failed
                // navigation Chromium commits an error page, which replaces it.
                route.abort("aborted");
            } else {
                route.resume();
            }
        });

        page.navigate(dashboardUrl());

        page.waitForSelector("#error:not(.hidden)");
        assertThat(page.textContent("#error .message")).contains("could not start");
        assertThat(page.isVisible("#loading")).isFalse();
        assertThat(documents)
                .as("the boot document and the reload that never replaced it")
                .hasSize(2);
    }

    /**
     * The close button's listener comes from main.js, and on this path main.js is exactly what
     * did not run. A control that looks live and does nothing is worse than none at all.
     */
    @Test
    void theBannerRaisedWhenTheShellNeverStartedCanBeDismissed() {
        page.route("**/peekaboot/ui/dashboard/tabs/meters.js", route -> route.abort());
        page.navigate(dashboardUrl());
        page.waitForSelector("#error:not(.hidden)");

        page.click("#error-close");

        page.waitForSelector("#error", new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN));
        assertThat(page.isVisible("#error")).isFalse();
    }

    /** The banner spans the page, so a close button at its right end is a long way for the mouse. */
    @Test
    void theBannerCloseSitsLeftOfTheMessage() {
        page.route("**/peekaboot/ui/dashboard/tabs/meters.js", route -> route.abort());
        page.navigate(dashboardUrl());
        page.waitForSelector("#error:not(.hidden)");

        BoundingBox closeBox = page.locator("#error-close").boundingBox();
        BoundingBox messageBox = page.locator("#error .message").boundingBox();

        assertThat(closeBox.x + closeBox.width).isLessThanOrEqualTo(messageBox.x);
    }

    /**
     * The recovery is the boot's, not every module script's. A dashboard that is up holds an
     * open trace overlay, filters and scroll position, and a reload would discard all of it -
     * so a module injected long after the boot (a chart library, say) losing its fetch has to
     * be left to the code that injected it. The element's own error listener runs after the
     * capture-phase one the recovery installs, so the page has already decided by then.
     */
    @Test
    void aModuleLostAfterTheDashboardIsUpDoesNotReloadIt() {
        List<String> documents = recordDocumentRequests();
        openDashboard();

        page.evaluate("() => new Promise(resolve => {"
                + " const script = document.createElement('script');"
                + " script.type = 'module';"
                + " script.src = './no-such-module.js';"
                + " script.addEventListener('error', resolve);"
                + " document.body.appendChild(script); })");

        assertThat(page.textContent("#build-info")).contains("peekaboot-testing-app");
        assertThat(documents).as("the boot document, and no reload after it").hasSize(1);
    }

    /**
     * The reload cannot wait for the load event alone. A half-connected network that loses a
     * module usually leaves another request hanging too, and the document then sits at
     * readyState "interactive" for good, so load never fires. Here the module graph fails and
     * the header logo never answers, which leaves the bounded wait as the only thing that can
     * start the reload.
     */
    @Test
    void theDashboardReloadsEvenWhenAnotherSubresourceNeverAnswers() {
        setStoredTheme("light");
        // Left unanswered for the whole test, so no document here ever fires its load event.
        page.route("**/peekaboot/ui/assets/logo-mark.png", route -> {});
        loseFirst("**/peekaboot/ui/dashboard/tabs/meters.js");

        page.navigate(dashboardUrl(), new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        page.waitForSelector("#build-info > *");

        assertThat(page.textContent("#build-info")).contains("peekaboot-testing-app");
    }

    /**
     * A marker is written before the reload commits, so a reload that never navigates - the
     * tab went offline, or was closed in between - leaves one behind. Honouring it forever
     * would spend the next episode's one retry on a reload that never happened, so it counts
     * only while it is recent.
     */
    @Test
    void aStaleRetryMarkerDoesNotSpendTheNextFailuresReload() {
        page.addInitScript("sessionStorage.setItem('peekaboot-dashboard-retried', String(Date.now() - 120000));");
        loseFirst("**/peekaboot/ui/dashboard/tabs/meters.js");

        page.navigate(dashboardUrl());
        page.waitForSelector("#build-info > *");

        assertThat(page.textContent("#build-info")).contains("peekaboot-testing-app");
    }

    /**
     * main.js reads locale/timezone preferences from localStorage during module
     * evaluation (before initTheme()/initTabs() etc. even run). In a storage-blocked
     * context (private browsing, some embedded/iframe contexts, strict cookie policies)
     * an unguarded read throws at import time and the whole module fails to evaluate -
     * no DOMContentLoaded listener ever gets attached, so the dashboard never boots.
     * Mirrors ThemeResolutionIT's resolveThemeDegradesToOsPreferenceWhenLocalStorageThrows.
     */
    @Test
    void dashboardStillBootsWhenLocalStorageReadThrows() {
        page.addInitScript("localStorage.getItem = () => { throw new Error('storage blocked'); };");

        openDashboard();

        assertThat(page.textContent("#build-info")).contains("peekaboot-testing-app");
    }

    /**
     * Changing the locale selector writes the new preference to localStorage before
     * re-fetching data. An unguarded write throwing there must not stop the fetch (or
     * escape as an uncaught exception from the change handler) - the dashboard should
     * simply fail to persist the preference and carry on. Waiting for the re-fetch's
     * response (carrying the new locale) is positive proof the handler ran past the
     * throwing write, not just that nothing crashed synchronously.
     */
    @Test
    void dashboardSurvivesLocalStorageWriteThrowingOnLocaleChange() {
        page.addInitScript("localStorage.setItem = () => { throw new Error('storage blocked'); };");
        List<String> pageErrors = new ArrayList<>();
        page.onPageError(pageErrors::add);
        openDashboard();

        page.waitForResponse(
                response -> response.url().contains("locale=de-DE"),
                () -> page.selectOption("#locale-select", "de-DE"));

        assertThat(pageErrors).isEmpty();
        assertThat(page.isVisible("#error")).isFalse();
    }

    /**
     * The banner a failed refresh raises, and the only way back out of it. Aborting the data
     * request is a real refusal by Chromium's network stack, and the dashboard is loaded
     * before the route is installed, so what fails is the refresh rather than the boot.
     */
    @Test
    void aFailedRefreshRaisesTheErrorBannerAndTheCloseButtonDismissesIt() {
        openDashboard();
        page.route("**/peekaboot/api/actuator/all/insights**", route -> route.abort());

        page.click("#refresh-btn");

        page.waitForSelector("#error:not(.hidden)");
        assertThat(page.textContent("#error .message")).startsWith("Failed to load data:");

        page.click("#error-close");

        page.waitForSelector("#error", new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN));
        assertThat(page.isVisible("#error")).isFalse();
    }

    /**
     * A refresh a newer one overtook has nothing to report: the newer one's data is on the page.
     * The older request is held at its route until the newer one has answered and is then
     * aborted, a real network failure that arrives last. The page has seen it once the browser
     * has reported it and one more task has run.
     */
    @Test
    void aFailedPollDoesNotRaiseTheBannerOverNewerData() {
        openDashboard();
        ParkedRequest overtaken = parkFirst("**/api/actuator/all/insights*");
        page.click("#refresh-btn");
        overtaken.awaitParked();
        page.waitForResponse("**/api/actuator/all/insights*", () -> page.click("#refresh-btn"));

        AtomicBoolean failureReported = new AtomicBoolean();
        page.onRequestFailed(request -> {
            if (request.url().contains("/api/actuator/all/insights")) {
                failureReported.set(true);
            }
        });
        overtaken.fail();
        page.waitForCondition(failureReported::get);
        page.evaluate("() => new Promise(resolve => setTimeout(resolve))");

        assertThat(page.isHidden("#error"))
                .as("the overtaken refresh's failure raises no banner")
                .isTrue();
        assertThat(page.locator("#build-info > *").count()).isPositive();
    }

    /**
     * The features decide which tabs exist, so the dashboard loads no data without them: a lost
     * features request is a failed refresh, and the next refresh asks again. The deep link to a
     * tab that needs a feature waits for that answer instead of falling back to Overview.
     */
    @Test
    void aFeaturesRequestThatFailsIsRetriedWithTheNextRefresh() {
        loseFirst("**/peekaboot/api/features");
        page.navigate(dashboardUrl("#traces"));
        page.waitForSelector("#error:not(.hidden)");

        page.click("#refresh-btn");
        page.waitForSelector(Dashboard.tabReadySelector("traces"));

        assertThat(page.url()).endsWith("#traces");
        assertThat(page.isHidden("#error")).isTrue();
        assertThat(dashboard.visibleTabs()).contains("insights", "lifecycle", "traces", "meters");
    }

    /**
     * Two refreshes can ask for the features at once, and the client answers the older request
     * with null. That is neither a set of features nor a failure. The older request is held at
     * its route until the newer one has brought the dashboard up, so its null arrives last: the
     * page has it once the browser has reported the response and one more task has run. Its body
     * is never read, so there is no finished response to wait for. The timezone toggle then
     * renders again from whatever features the shell holds.
     */
    @Test
    void aFeaturesRequestANewerOneOvertookLeavesTheFeaturesInPlace() {
        ParkedRequest overtaken = parkFirst("**/peekaboot/api/features");
        page.navigate(dashboardUrl("#traces"));
        overtaken.awaitParked();
        page.click("#refresh-btn");
        page.waitForSelector(Dashboard.tabReadySelector("traces"));

        page.waitForResponse("**/peekaboot/api/features", overtaken::resume);
        page.evaluate("() => new Promise(resolve => setTimeout(resolve))");
        page.click("#timezone-toggle");

        assertThat(page.url()).endsWith("#traces");
        assertThat(page.isHidden("#error")).isTrue();
        assertThat(dashboard.visibleTabs()).contains("insights", "lifecycle", "traces", "meters");
    }

    /**
     * The shell does not act on a hash change while it has no features, so their first answer
     * replays whatever the hash says by then, Overview included: here the reader opened
     * Environment and went Back during the outage.
     */
    @Test
    void aHashChangeDuringAFeaturesOutageIsHonouredOnceTheFeaturesArrive() {
        loseFirst("**/peekaboot/api/features");
        page.navigate(dashboardUrl());
        page.waitForSelector("#error:not(.hidden)");
        page.click(Dashboard.tabButton("environment"));
        page.goBack();

        page.click("#refresh-btn");
        page.waitForFunction("() => document.getElementById('last-updated').textContent !== ''");

        assertThat(dashboard.selectedTab()).isEqualTo("overview");
        assertThat(page.getAttribute(".pk-tab-panel.active", "id")).isEqualTo("overview-tab");
    }

    /**
     * A trace link followed while the shell has no features opens no overlay, because the
     * overlay keeps the features it is handed for its whole lifetime. The hash is set in the
     * page, as a pasted link does, and the read waits until the page's own hashchange listeners
     * have run. The refresh that brings the features then opens the trace.
     */
    @Test
    void aTraceLinkFollowedDuringAFeaturesOutageOpensOnceTheFeaturesArrive() {
        openPersonsPage();
        String traceId = toolbar.traceId();
        loseFirst("**/peekaboot/api/features");
        page.navigate(dashboardUrl());
        page.waitForSelector("#error:not(.hidden)");

        page.evaluate(
                "hash => new Promise(resolve => {"
                        + " window.addEventListener('hashchange', () => setTimeout(resolve), {once: true});"
                        + " location.hash = hash; })",
                "#traces/" + traceId);
        assertThat(page.locator(TraceOverlay.HOST).count())
                .as("overlays opened without features")
                .isZero();

        page.click("#refresh-btn");
        overlay.awaitTrace(traceId);
    }

    /**
     * The timezone toggle switches which zone every rendered timestamp is read in, says which
     * one is showing, and remembers the choice. The readout has to become the server's real
     * zone from the payload - "Unknown" is what it says when nothing arrived - and the button
     * has to name the direction, since "Server"/"Browser" alone is not a usable button name.
     * The two zone ids are not compared: the server here is this same JVM.
     */
    @Test
    void theTimezoneToggleSwitchesToServerTimeAndPersists() {
        openDashboard();
        assertThat(page.textContent("#timezone-label")).isEqualTo("Browser");

        page.click("#timezone-toggle");

        assertThat(page.textContent("#timezone-label")).isEqualTo("Server");
        String serverZone = page.textContent("#tz-info");
        assertThat(serverZone).isEqualTo(ZoneId.systemDefault().getId());
        assertThat(page.getAttribute("#timezone-toggle", "aria-label")).contains("Switch to browser timezone");

        page.reload();
        page.waitForSelector("#loading", new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN));

        assertThat(page.textContent("#timezone-label"))
                .as("the choice is kept under peekaboot-use-server-tz")
                .isEqualTo("Server");
        assertThat(page.textContent("#tz-info")).isEqualTo(serverZone);
    }

    /**
     * Choosing a locale re-fetches with it and re-renders the dates in it. The Build card's
     * timestamp is the assertion: German renders the month as a number where en-US spells it,
     * so a locale that reached the request but not the render fails here.
     */
    @Test
    void changingTheLocaleRerendersDatesInIt() {
        openDashboard();
        page.waitForSelector("#build-info .pk-kv");
        String english = dashboard.kvValue("#build-info", "Built");

        page.waitForResponse(
                response -> response.url().contains("locale=de-DE") && response.status() == 200,
                () -> page.selectOption("#locale-select", "de-DE"));
        page.waitForFunction(
                "(before) => document.querySelector('#build-info')?.textContent.includes(before) === false", english);

        assertThat(dashboard.kvValue("#build-info", "Built"))
                .as("the same instant, rendered in the chosen locale")
                .isNotEqualTo(english);
    }
}
