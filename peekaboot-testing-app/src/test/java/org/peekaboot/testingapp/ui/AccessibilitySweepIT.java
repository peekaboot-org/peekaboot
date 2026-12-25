package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.deque.html.axecore.playwright.AxeBuilder;
import com.deque.html.axecore.results.AxeResults;
import com.deque.html.axecore.results.Rule;
import com.microsoft.playwright.options.ColorScheme;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.entity.GoodsReceipt;
import org.peekaboot.testingapp.integration.OrderFixtures;
import org.peekaboot.testingapp.integration.TrackingFixtures;
import org.peekaboot.testingapp.repository.GoodsReceiptRepository;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.peekaboot.testingapp.repository.TrackingEventRepository;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * axe-core over Peekaboot's four surfaces and the demo's hub and banner, at the WCAG levels the
 * project holds itself to.
 * {@code AccessibilityIT} pins the regressions this project has actually had, one assertion
 * each; this is the other direction - a control that arrives unlabelled, a contrast pair
 * nobody measured, a landmark that stopped being one. Neither replaces the other: the sweep
 * says nothing about the reasoning behind a targeted test, and a targeted test cannot notice a
 * rule nobody thought of.
 */
class AccessibilitySweepIT extends PlaywrightTestBase {

    /** WCAG 2.1 A and AA, the level the project's contrast work targets; axe's own best practices are advisory. */
    private static final List<String> WCAG_AA = List.of("wcag2a", "wcag2aa", "wcag21a", "wcag21aa");

    @Autowired
    private TrackingEventRepository trackingEvents;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    @Autowired
    private GoodsReceiptRepository goodsReceipts;

    /** The overlay tabs after its landing Spans tab, each with what it renders once it holds content. */
    private static final Map<String, String> OVERLAY_TAB_CONTENT = Map.of(
            "queries", ".pk-query-item",
            "logs", ".pk-log",
            "request", ".pk-request-section");

    /**
     * Every tab the strip shows, one sweep each: an inactive panel is {@code display: none},
     * which axe skips, so a violation inside one is invisible until that tab is the shown one.
     */
    @Test
    void theDashboardHasNoAccessibilityViolations() {
        // the Traces and Health tabs render as empty lists until some trace or health call exists,
        // and an empty list has no rows to find a violation in - so this class seeds its own
        String traceId = seedAnHttpTrace();
        page.request().get(baseUrl + "/peekaboot/api/health");

        openDashboard();

        for (String tabId : dashboard.visibleTabs()) {
            dashboard.openTab(tabId);
            if ("traces".equals(tabId)) {
                dashboard.awaitListedTrace(traceId);
            }
            if ("health".equals(tabId)) {
                page.click("#health-calls .pk-health-toggle");
                page.waitForSelector("#health-calls .pk-health-detail .pk-health-components");
            }
            assertNoViolations("the " + tabId + " tab", sweep());
        }
    }

    /**
     * Every overlay tab, one sweep each, over one trace that fills them all: the persons page
     * with {@code ?error=true} runs a query and logs an ERROR with a stack trace. On the Spans
     * tab the all-details switch is clicked first, so every span's panels - attributes (tags,
     * the span-id copy control, the error section), its query and its logs - are open for the
     * sweep instead of sitting in the {@code display: none} axe skips.
     *
     * <p>Opened over the dashboard rather than from the toolbar, so the document around it is
     * Peekaboot's own: the sample app's pages are the consumer's markup, and a sweep of them
     * would report the consumer's own oversights as Peekaboot's.
     */
    @Test
    void theTraceOverlayHasNoAccessibilityViolations() {
        String traceId = openPageThatLogsAnError();

        openTraceDeepLink(traceId);
        overlay.waitFor(".pk-tab");
        overlay.click(".pk-gantt-all-details");
        overlay.waitFor(".pk-gantt-span--open");
        assertNoViolations("the overlay's spans tab", sweep());

        OVERLAY_TAB_CONTENT.forEach((tab, content) -> {
            overlay.openTab(tab);
            overlay.waitFor(content);
            assertNoViolations("the overlay's " + tab + " tab", sweep());
        });
    }

    /**
     * The bar lives in a shadow root on a page Peekaboot does not own, so the sweep is scoped
     * to that root: what the sample app's own markup does is not Peekaboot's to answer for.
     */
    @Test
    void theDevToolbarHasNoAccessibilityViolations() {
        openPersonsPage();
        toolbar.traceId();

        assertNoViolations(
                "the dev toolbar",
                new AxeBuilder(page)
                        .include("#peekaboot-toolbar-host")
                        .withTags(WCAG_AA)
                        .analyze());
    }

    /** Unscoped: the whole document is Peekaboot's own markup here, unlike the toolbar's host page. */
    @Test
    void theErrorPageHasNoAccessibilityViolations() {
        page.navigate(baseUrl + "/boom");
        page.waitForSelector(".pk-error");

        assertNoViolations("the error page", sweep());
    }

    /**
     * The demo's own markup, in both colour schemes, with one card in its ran state: the outcome
     * and the Open trace link only exist after a run, so a sweep of the fresh hub would skip them.
     */
    @Test
    void theScenarioHubHasNoAccessibilityViolations() {
        for (ColorScheme scheme : List.of(ColorScheme.LIGHT, ColorScheme.DARK)) {
            emulateOsColorScheme(scheme);
            page.navigate(baseUrl + "/");
            ScenarioHub.run(page, "order-stats");
            ScenarioHub.awaitLink(page, "order-stats");

            assertNoViolations("the scenario hub in " + scheme, sweep());
        }
    }

    /**
     * Scoped to the banner: the rest of a scenario page is plain sample markup, the banner is
     * what a visitor reads first.
     */
    @Test
    void thePageBannerHasNoAccessibilityViolations() {
        for (ColorScheme scheme : List.of(ColorScheme.LIGHT, ColorScheme.DARK)) {
            emulateOsColorScheme(scheme);
            page.navigate(baseUrl + "/orders/stats");
            page.waitForSelector("#banner-trace:not([hidden])");

            assertNoViolations(
                    "the page banner in " + scheme,
                    new AxeBuilder(page)
                            .include("#scenario-banner")
                            .withTags(WCAG_AA)
                            .analyze());
        }
    }

    /** The pages with a form, swept whole: their labels and controls are what a visitor has to get through. */
    @Test
    void theFormPagesHaveNoAccessibilityViolations() {
        CustomerOrder order = OrderFixtures.seedOrder(orderRepository, orderLineRepository, 1L, "WIDGET-1");
        for (ColorScheme scheme : List.of(ColorScheme.LIGHT, ColorScheme.DARK)) {
            emulateOsColorScheme(scheme);
            page.navigate(baseUrl + "/goods-receipts");
            assertNoViolations("the goods receipt page in " + scheme, sweep());

            page.navigate(baseUrl + "/returns/new?order=" + order.getReference());
            assertNoViolations("the return form in " + scheme, sweep());

            page.click("#return-form button");
            page.waitForURL(url -> url.contains("/returns/") && !url.contains("/returns/new"));
            assertNoViolations("a return's confirmation in " + scheme, sweep());
        }
    }

    /**
     * The tables at a phone's width, where they scroll sideways: a scroll region the keyboard can't reach hides its
     * columns from anyone without a pointer. The banner sweep above leaves the rest of the page out.
     */
    @Test
    void theScenarioTablesScrollByKeyboardOnAPhone() {
        TrackingFixtures.seedParcel(trackingEvents);
        seedAReceipt();
        page.setViewportSize(390, 844);
        for (String path : List.of(
                "/persons",
                "/orders",
                "/orders/stats",
                "/checkout",
                "/cart",
                "/tracking/PB-4711-2093",
                "/goods-receipts")) {
            page.navigate(baseUrl + path);

            assertNoViolations(
                    "the table on " + path,
                    new AxeBuilder(page)
                            .include(".table-wrap")
                            .withTags(WCAG_AA)
                            .analyze());
        }
    }

    private void seedAReceipt() {
        GoodsReceipt receipt = new GoodsReceipt();
        receipt.setSku("WIDGET-1");
        receipt.setQuantity(24);
        receipt.setDeliveryNote("DN-2041");
        receipt.setReceivedAt(Instant.now());
        goodsReceipts.save(receipt);
    }

    private AxeResults sweep() {
        return new AxeBuilder(page).withTags(WCAG_AA).analyze();
    }

    private static void assertNoViolations(String surface, AxeResults results) {
        assertThat(results.getViolations())
                .as("axe-core violations on %s: %s", surface, describe(results.getViolations()))
                .isEmpty();
    }

    /** The rule id and the nodes it failed on; the raw result object prints as an object reference. */
    private static String describe(List<Rule> violations) {
        return violations.stream()
                .map(rule -> rule.getId() + " on " + rule.getNodes().size() + " node(s): " + rule.getHelp()
                        + rule.getNodes().stream()
                                .map(node -> node.getTarget() + " " + node.getHtml())
                                .toList())
                .toList()
                .toString();
    }
}
