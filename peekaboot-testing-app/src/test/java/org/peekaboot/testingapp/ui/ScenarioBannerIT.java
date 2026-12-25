package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.peekaboot.testingapp.entity.CartLine;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.integration.OrderFixtures;
import org.peekaboot.testingapp.inventory.InventoryRepository;
import org.peekaboot.testingapp.repository.CartLineRepository;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** The banner tells a visitor what the page demonstrates and links the trace it just made. */
@ResourceLock(OrderFixtures.CART)
class ScenarioBannerIT extends SeededPersonTestBase {

    private static final String VISIBLE_TRACE_LINK = "#banner-trace:not([hidden])";

    @Autowired
    private CartLineRepository cartLines;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    @Autowired
    private InventoryRepository inventoryRepository;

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

        page.click("#person-edit-form button[type=submit]");
        page.waitForURL(baseUrl + "/persons/" + person.getId() + "?via=*");
        String save = assertViaNamesThePostTo("/persons/" + person.getId());

        page.waitForSelector("#banner-via:not([hidden])");
        assertThat(page.locator("#banner-via").evaluate("link => link.href"))
                .isEqualTo(dashboardUrl("#traces/" + save + "/spans"));
    }

    @Test
    void theViaLinkOfACheckoutOpensItsSpans() {
        List<CartLine> cart = OrderFixtures.fillCart(cartLines);
        try {
            page.navigate(baseUrl + "/checkout");

            page.click("#pay-form button[type=submit]");
            page.waitForURL(baseUrl + "/checkout/*?via=*");
            URI confirmation = URI.create(page.url());
            try {
                String payment = confirmation.getQuery().substring("via=".length());
                page.waitForSelector("#banner-via:not([hidden])");
                assertThat(page.locator("#banner-via").evaluate("link => link.href"))
                        .isEqualTo(dashboardUrl("#traces/" + payment + "/spans"));
            } finally {
                removeOrder(confirmation.getPath().substring("/checkout/".length()));
            }
        } finally {
            cartLines.deleteAll(cart);
        }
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

    /** A screen reader reads the banner in DOM order, so no item may be shown ahead of one the DOM puts first. */
    @Test
    void theBannerReadsInTheOrderItIsShown() {
        page.navigate(baseUrl + "/orders/stats");
        page.waitForSelector(VISIBLE_TRACE_LINK);

        Object shownAhead = page.locator("#scenario-banner").evaluate("""
                banner => {
                    const shown = [...banner.children]
                            .filter(item => !item.hidden)
                            .map(item => ({name: item.id || item.className, box: item.getBoundingClientRect()}));
                    const ahead = (a, b) => a.box.bottom <= b.box.top
                            || (a.box.top < b.box.bottom && a.box.left < b.box.left);
                    return shown.filter((item, i) => i > 0 && ahead(item, shown[i - 1]))
                            .map(item => item.name);
                }""");

        assertThat(shownAhead).as("items shown ahead of their DOM predecessor").isEqualTo(List.of());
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

    /** Deletes the order and gives back the stock it took, leaving what other classes put in the database. */
    private void removeOrder(String reference) {
        CustomerOrder order = orderRepository.findByReference(reference).orElseThrow();
        orderLineRepository
                .findByOrderId(order.getId())
                .forEach(line -> inventoryRepository.addStock(line.getSku(), line.getQuantity()));
        OrderFixtures.deleteOrder(orderRepository, orderLineRepository, order);
    }

    /** A context of its own, since the property is read once at startup. */
    @Nested
    @TestPropertySource(properties = "app.showcase.banner=false")
    class WithTheBannerSwitchedOff extends PlaywrightTestBase {

        @Test
        void theBannerCanBeSwitchedOff() {
            for (String path : List.of("/persons", "/orders", "/orders/stats")) {
                page.navigate(baseUrl + path);

                assertThat(page.locator("h1").count()).as("heading of %s", path).isEqualTo(1);
                assertThat(page.locator("#scenario-banner").count())
                        .as("banners on %s", path)
                        .isZero();
            }
        }
    }
}
