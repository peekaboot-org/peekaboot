package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.RequestOptions;
import com.microsoft.playwright.options.WaitForSelectorState;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.fixtures.RequestEchoController;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.integration.ServerTiming;
import org.peekaboot.testingapp.integration.StartsContainers;
import org.peekaboot.testingapp.integration.TestImages;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;

/**
 * The Traces list filtered by the call types a trace holds, on traces the testing app made against a
 * real Redis: an order that read and wrote the product cache, a page that only queried the database,
 * and a request that called neither.
 */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cache.type=redis")
class TraceCallTypeFilterIT extends PlaywrightTestBase {

    private static final Pattern CALL_TYPE_PARAM = Pattern.compile("[?&]callType=([^&]*)");

    private static final String CHIPS = "#traces-call-filter .pk-gantt-legend__button";

    @Container
    @ServiceConnection
    static final GenericContainer<?> REDIS = new GenericContainer<>(TestImages.REDIS).withExposedPorts(6379);

    private String orderTrace;
    private String pageTrace;
    private String plainTrace;

    /** Each trace is awaited until the call type it is here for is in it, so a listing that misses one is the filter's doing. */
    @BeforeEach
    void seedTracesOfEachKind() {
        orderTrace = traceOf(page.request()
                .post(
                        baseUrl + contextPath() + "/api/orders",
                        RequestOptions.create()
                                .setHeader("Content-Type", "application/json")
                                .setData("{\"customerId\":1,\"sku\":\"WIDGET-3\",\"quantity\":1}")));
        pageTrace = traceOf(page.request().get(baseUrl + contextPath() + "/persons"));
        plainTrace = traceOf(page.request().get(baseUrl + contextPath() + RequestEchoController.MDC_KEYS_PATH));
        awaitTrace(orderTrace, holding("DATA_STORE"));
        awaitTrace(pageTrace, holding("SQL"));
        awaitTrace(plainTrace, ROOT_SPAN_EXPORTED);
    }

    @Test
    void aChipListsTheTracesHoldingItsCallType() {
        openTracesTabWith(orderTrace, pageTrace, plainTrace);

        Response dataStoreListing = press("DATA_STORE");

        assertThat(callTypeOf(dataStoreListing)).isEqualTo("DATA_STORE");
        awaitListed(List.of(orderTrace), List.of(pageTrace, plainTrace));
        assertThat(pressedChips()).containsExactly("DATA_STORE");
        assertThat(page.url()).endsWith("#traces?calls=DATA_STORE");
        assertThat(page.textContent("#traces-active-filter")).contains("Calls: Data store");

        press("DATA_STORE");
        Response sqlListing = press("SQL");

        assertThat(callTypeOf(sqlListing)).isEqualTo("SQL");
        awaitListed(List.of(orderTrace, pageTrace), List.of(plainTrace));
        assertThat(page.url()).endsWith("#traces?calls=SQL");
    }

    @Test
    void severalChipsListTheTracesHoldingAnyOfThem() {
        openTracesTabWith(orderTrace, pageTrace, plainTrace);
        press("DATA_STORE");

        Response both = press("SQL");

        assertThat(callTypeOf(both)).isEqualTo("SQL,DATA_STORE");
        awaitListed(List.of(orderTrace, pageTrace), List.of(plainTrace));
        assertThat(pressedChips()).containsExactly("SQL", "DATA_STORE");
        assertThat(page.url()).endsWith("#traces?calls=SQL%2CDATA_STORE");
    }

    @Test
    void clearFilterReleasesTheChips() {
        openTracesTabWith(orderTrace, pageTrace, plainTrace);
        press("DATA_STORE");

        Response cleared = page.waitForResponse(
                response -> response.url().contains("/api/traces?"), () -> page.click("#traces-filter-clear"));

        assertThat(callTypeOf(cleared)).isNull();
        assertThat(pressedChips()).isEmpty();
        assertThat(page.url()).endsWith("#traces");
        awaitListed(List.of(orderTrace, pageTrace, plainTrace), List.of());
    }

    /** A shared link restores the chips, in either case, and a call type this version does not have is dropped and corrected. */
    @Test
    void aDeepLinkRestoresTheChipsAndDropsAnUnknownCallType() {
        openDashboard("#traces?calls=data_store,FOO", Dashboard.traceItem(orderTrace));

        assertThat(pressedChips()).containsExactly("DATA_STORE");
        assertThat(page.url()).endsWith("#traces?calls=DATA_STORE");
        awaitListed(List.of(orderTrace), List.of(pageTrace, plainTrace));
    }

    @Test
    void theChipsAreKeptWhenTheTabIsLeftAndOpenedAgain() {
        openTracesTabWith(orderTrace, pageTrace, plainTrace);
        press("DATA_STORE");

        dashboard.openTab("meters");
        dashboard.openTab("traces");

        assertThat(pressedChips()).containsExactly("DATA_STORE");
        assertThat(page.url()).endsWith("#traces?calls=DATA_STORE");
    }

    private void openTracesTabWith(String... traceIds) {
        openDashboard();
        dashboard.openTracesTab();
        for (String traceId : traceIds) {
            dashboard.awaitListedTrace(traceId);
        }
    }

    /** Presses the chip and returns the listing the press asked for. */
    private Response press(String callType) {
        return page.waitForResponse(
                response -> response.url().contains("/api/traces?"),
                () -> page.click(CHIPS + "[data-call-type='" + callType + "']"));
    }

    /** Waits for the list to show exactly the given ones of the three traces. */
    private void awaitListed(List<String> listed, List<String> unlisted) {
        listed.forEach(dashboard::awaitListedTrace);
        unlisted.forEach(traceId -> page.waitForSelector(
                Dashboard.traceItem(traceId),
                new Page.WaitForSelectorOptions().setState(WaitForSelectorState.DETACHED)));
    }

    @SuppressWarnings("unchecked")
    private List<String> pressedChips() {
        return (List<String>)
                page.evaluate("() => [...document.querySelectorAll('#traces-call-filter [aria-pressed=\"true\"]')]"
                        + ".map(chip => chip.dataset.callType)");
    }

    /** A JS predicate on the trace JSON: some span in the tree has the call type. */
    private static String holding(String callType) {
        return "trace => { const holds = span => !span ? false : span.callType === '" + callType
                + "' || (span.children || []).some(holds); return holds(trace.data.rootSpan); }";
    }

    private static String traceOf(APIResponse response) {
        assertThat(response.status()).isLessThan(300);
        return ServerTiming.traceId(response.headers().get("server-timing"));
    }

    /** The call types traces.js asked the listing endpoint for, or null when it named none. */
    private static String callTypeOf(Response listing) {
        Matcher matcher = CALL_TYPE_PARAM.matcher(listing.url());
        return matcher.find() ? URLDecoder.decode(matcher.group(1), StandardCharsets.UTF_8) : null;
    }
}
