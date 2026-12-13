package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Response;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The banner tells a visitor what the page demonstrates and links the trace it just made. */
class ScenarioBannerIT extends SeededPersonTestBase {

    private static final String VISIBLE_TRACE_LINK = "#banner-trace:not([hidden])";

    @Test
    void theBannerLinksThePagesOwnTraceOnItsFocusSpan() {
        page.navigate(baseUrl + "/orders/stats");
        String traceId = toolbar.traceId();
        JsonNode trace = awaitTrace(
                traceId,
                "trace => trace.summary.complete && trace.summary.issues.some(issue => issue.type === 'SLOW_QUERY')");
        String slowQuerySpan = ScenarioHub.firstIssueSpan(trace, "SLOW_QUERY");
        page.waitForSelector(VISIBLE_TRACE_LINK);

        assertThat(page.locator("#banner-trace").evaluate("link => link.href"))
                .isEqualTo(dashboardUrl("#traces/" + traceId + "/spans?span=" + slowQuerySpan));
    }

    @Test
    void aPageReachedByARedirectLinksTheRequestThatSentIt() {
        page.navigate(baseUrl + "/persons/" + person.getId() + "/edit");

        Response save = page.waitForResponse(
                response -> response.request().method().equals("POST") && response.status() == 302,
                () -> page.click("#person-edit-form button[type=submit]"));
        page.waitForURL(baseUrl + "/persons/" + person.getId() + "?via=*");

        page.waitForSelector("#banner-via:not([hidden])");
        assertThat(page.locator("#banner-via").evaluate("link => link.href"))
                .isEqualTo(dashboardUrl("#traces/" + traceIdOf(save) + "/spans"));
    }

    @Test
    void aPageWithoutAViaShowsNoViaLink() {
        page.navigate(baseUrl + "/persons");

        // The via link is settled before the page's own trace is awaited, so a shown trace link proves it ran.
        page.waitForSelector(VISIBLE_TRACE_LINK);
        assertThat(page.locator("#banner-via").isHidden()).isTrue();
        assertThat(page.locator("#banner-via").getAttribute("href")).isNull();
    }

    @Test
    void theBannerLinksBackToTheHub() {
        page.navigate(baseUrl + "/persons");

        page.click("#scenario-banner .banner__hub");

        page.waitForURL(baseUrl + "/");
        assertThat(page.locator("#scenario-hub").count()).isEqualTo(1);
    }

    /**
     * Fails only if the hub includes the banner and a scenario owns {@code /}; ScenarioCatalogueTest guards the latter.
     */
    @Test
    void theHubCarriesNoBanner() {
        page.navigate(baseUrl + "/");

        page.waitForSelector("#scenario-hub");
        assertThat(page.locator("#scenario-banner").count()).isZero();
    }

    /** Guards Peekaboot's error page, not the app: its template renders no banner whatever model the app adds. */
    @Test
    void theErrorPageCarriesNoBanner() {
        page.navigate(baseUrl + "/boom");

        page.waitForSelector(".pk-error");
        assertThat(page.locator("#scenario-banner").count()).isZero();
    }
}
