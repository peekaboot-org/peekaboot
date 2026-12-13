package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.Route;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.integration.ScheduledJobs;
import org.peekaboot.testingapp.order.OrderReconciler;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.peekaboot.testingapp.showcase.Theme;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import tools.jackson.databind.JsonNode;

class ScenarioHubIT extends PlaywrightTestBase {

    @Autowired
    private ScenarioCatalogue catalogue;

    @Autowired
    private ScheduledTaskHolder scheduledTaskHolder;

    @Test
    void theHubListsEveryScenarioGroupedByThemeWithPlaceOrderFirst() {
        page.navigate(baseUrl + "/");

        assertThat(page.locator(ScenarioHub.CARDS).evaluateAll("cards => cards.map(c => c.dataset.scenario)"))
                .isEqualTo(catalogue.all().stream().map(Scenario::id).toList());
        assertThat(page.locator("#scenario-hub h2").allTextContents())
                .isEqualTo(
                        catalogue.byTheme().keySet().stream().map(Theme::title).toList());
        assertThat(page.locator(ScenarioHub.CARDS).first().getAttribute("data-scenario"))
                .isEqualTo("place-order");
    }

    @Test
    void theHubLinksTheDashboardAndSwaggerUi() {
        page.navigate(baseUrl + "/");
        Locator links = page.locator("#scenario-hub header a");

        assertThat(links.allTextContents()).containsExactly("Peekaboot dashboard", "Swagger UI");
        for (Locator link : links.all()) {
            String href = link.getAttribute("href");
            assertThat(page.request().get(baseUrl + href).status())
                    .as("GET %s", href)
                    .isEqualTo(200);
        }
    }

    @Test
    void runningAScenarioShowsItsAnswerAndLinksItsFocusSpan() {
        page.navigate(baseUrl + "/");

        Response answer = page.waitForResponse(
                response -> response.url().endsWith("/orders/stats"), () -> ScenarioHub.run(page, "order-stats"));
        String traceId = traceIdOf(answer);
        JsonNode trace =
                awaitTrace(traceId, "trace => trace.summary.issues.some(issue => issue.type === 'SLOW_QUERY')");
        String slowQuerySpan = ScenarioHub.firstIssueSpan(trace, "SLOW_QUERY");
        ScenarioHub.awaitLink(page, "order-stats");

        assertThat(ScenarioHub.awaitOutcome(page, "order-stats", "200, as expected"))
                .startsWith("200, as expected");
        assertThat(page.locator(ScenarioHub.card("order-stats") + " .scenario__trace")
                        .evaluate("link => link.href"))
                .isEqualTo(dashboardUrl("#traces/" + traceId + "/spans?span=" + slowQuerySpan));
    }

    @Test
    void aPostScenarioLinksThePostsOwnTrace() {
        page.navigate(baseUrl + "/");
        String hubTrace = toolbar.traceId();

        Response answer = page.waitForResponse(
                response -> response.url().endsWith("/api/orders")
                        && "POST".equals(response.request().method()),
                () -> ScenarioHub.run(page, "place-order"));
        String traceId = traceIdOf(answer);
        String href = ScenarioHub.awaitLink(page, "place-order");
        JsonNode trace = awaitTrace(traceId, "trace => trace.summary.complete");

        assertThat(ScenarioHub.traceIdOf(href)).isEqualTo(traceId).isNotEqualTo(hubTrace);
        assertThat(href)
                .endsWith("/spans?span=" + spanIdNamed(trace.path("data").path("rootSpan"), "order.placed"));
    }

    /** Spring resolves the exception into the 409 before the observation sees it, so the trace has no cause to wait for. */
    @Test
    void anExpectedFailureReadsAsExpectedAndLinksItsClientError() {
        page.navigate(baseUrl + "/");

        Response answer = page.waitForResponse(
                response -> response.url().endsWith("/api/orders")
                        && "POST".equals(response.request().method()),
                () -> ScenarioHub.run(page, "out-of-stock"));
        String traceId = traceIdOf(answer);
        ScenarioHub.awaitLink(page, "out-of-stock");
        JsonNode trace = awaitTrace(
                traceId,
                "trace => trace.summary.complete && trace.summary.issues.some(issue => issue.type === 'CLIENT_ERROR')");

        assertThat(ScenarioHub.awaitOutcome(page, "out-of-stock", "409, as expected"))
                .startsWith("409, as expected");
        assertThat(trace.path("summary").path("cause").isNull())
                .as("the card's text says nothing failed")
                .isTrue();
        assertThat(page.locator(ScenarioHub.card("out-of-stock") + " .scenario__trace")
                        .evaluate("link => link.href"))
                .isEqualTo(dashboardUrl(
                        "#traces/" + traceId + "/spans?span=" + ScenarioHub.firstIssueSpan(trace, "CLIENT_ERROR")));
    }

    @Test
    void aScenarioWithoutAFocusSpanLinksItsTab() {
        page.navigate(baseUrl + "/");

        ScenarioHub.run(page, "partner-feed-import");

        assertThat(ScenarioHub.awaitLink(page, "partner-feed-import")).endsWith("/logs");
    }

    @Test
    void runningTwiceLinksTheSecondRun() {
        page.navigate(baseUrl + "/");
        ScenarioHub.run(page, "order-stats");
        String firstHref = ScenarioHub.awaitLink(page, "order-stats");
        page.waitForSelector(ScenarioHub.card("order-stats") + " .scenario__run:not([disabled])");

        Response second = page.waitForResponse(
                response -> response.url().endsWith("/orders/stats"), () -> ScenarioHub.run(page, "order-stats"));
        String secondHref = ScenarioHub.awaitLink(page, "order-stats");

        assertThat(ScenarioHub.traceIdOf(secondHref))
                .isEqualTo(traceIdOf(second))
                .isNotEqualTo(ScenarioHub.traceIdOf(firstHref));
    }

    @Test
    void aRunWhoseFetchFailsSaysSo() {
        page.route("**/orders/stats", Route::abort);
        page.navigate(baseUrl + "/");

        ScenarioHub.run(page, "order-stats");

        assertThat(ScenarioHub.awaitOutcome(page, "order-stats", "The request failed"))
                .startsWith("The request failed");
        page.waitForSelector(ScenarioHub.card("order-stats") + " .scenario__run:not([disabled])");
        assertThat(page.isHidden(ScenarioHub.card("order-stats") + " .scenario__trace"))
                .isTrue();
    }

    @Test
    void aBackgroundCardWithNoRunNamesItsSchedule() {
        page.navigate(baseUrl + "/");

        page.click(ScenarioHub.card("failing-job") + " .scenario__latest");

        assertThat(ScenarioHub.awaitOutcome(page, "failing-job", "No run yet"))
                .isEqualTo("No run yet. It runs every 5 minutes.");
    }

    @Test
    void aListedTraceWithAMalformedIdCountsAsNoRun() {
        List<String> traceReads = new CopyOnWriteArrayList<>();
        page.onRequest(request -> {
            if (request.url().contains("/api/traces/")) {
                traceReads.add(request.url());
            }
        });
        page.route(
                "**/peekaboot/api/traces?*",
                route -> route.fulfill(new Route.FulfillOptions()
                        .setContentType("application/json")
                        .setBody("{\"traces\":[{\"summary\":{\"traceId\":\"../../x\"}}]}")));
        page.navigate(baseUrl + "/");

        page.click(ScenarioHub.card("failing-job") + " .scenario__latest");

        assertThat(ScenarioHub.awaitOutcome(page, "failing-job", "No run yet"))
                .isEqualTo("No run yet. It runs every 5 minutes.");
        assertThat(traceReads).isEmpty();
        assertThat(page.isHidden(ScenarioHub.card("failing-job") + " .scenario__trace"))
                .isTrue();
    }

    @Test
    void aFailedListingSaysSoInsteadOfNoRun() {
        page.route("**/peekaboot/api/traces?*", route -> route.fulfill(new Route.FulfillOptions().setStatus(500)));
        page.navigate(baseUrl + "/");

        page.click(ScenarioHub.card("failing-job") + " .scenario__latest");

        assertThat(ScenarioHub.awaitOutcome(page, "failing-job", "The request failed"))
                .doesNotContain("No run yet");
        page.waitForSelector(ScenarioHub.card("failing-job") + " .scenario__latest:not([disabled])");
    }

    @Test
    void aBackgroundCardLinksTheLatestRunOfItsJob() {
        page.navigate(baseUrl + "/");
        Instant before = Instant.now();
        String firedTrace = ScheduledJobs.run(scheduledTaskHolder, OrderReconciler.class, "reconcileOrders");
        awaitListedTrace(
                "rootActionType=SCHEDULED_JOB&rootOperation=orderReconciler.reconcileOrders&limit=50",
                "summary => summary.traceId === '" + firedTrace + "'");

        page.click(ScenarioHub.card("order-reconciler") + " .scenario__latest");
        String linkedTrace = ScenarioHub.traceIdOf(ScenarioHub.awaitLink(page, "order-reconciler"));

        // Other classes fire the same job concurrently, so the latest run is this one or a later one.
        JsonNode summary =
                awaitTrace(linkedTrace, "trace => trace.summary.rootOperation").path("summary");
        assertThat(summary.path("rootOperation").asString()).contains("reconcileOrders");
        assertThat(Instant.parse(summary.path("startTime").asString())).isAfterOrEqualTo(before);
    }

    private static String spanIdNamed(JsonNode span, String name) {
        if (name.equals(span.path("name").asString())) {
            return span.path("spanId").asString();
        }
        for (JsonNode child : span.path("children")) {
            String found = spanIdNamed(child, name);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
