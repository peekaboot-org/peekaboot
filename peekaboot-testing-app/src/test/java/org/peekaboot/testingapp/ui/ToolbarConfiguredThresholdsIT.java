package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.integration.OrderFixtures;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * The bar and the overlay it opens colour by the effective thresholds, not by the defaults. No
 * span, query or trace is slow here however long it takes, so each assertion reads the opposite
 * of what the defaults would show.
 */
@TestPropertySource(
        properties = {
            "peekaboot.tracing.slow-span-threshold=10m",
            "peekaboot.tracing.very-slow-span-threshold=10m",
            "peekaboot.tracing.slow-query-threshold=10m",
            "peekaboot.tracing.slow-trace-threshold=10m"
        })
class ToolbarConfiguredThresholdsIT extends PlaywrightTestBase {

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    /**
     * The list and the overlay header colour a trace by its SLOW reason; the bar has to agree. The
     * report sleeps past the default one-second slow-trace threshold, which this class raises, and
     * Swagger UI's idle bar picks up its trace from the fetch.
     */
    @Test
    void theBarColoursTheDurationByTheTracesSlowVerdict() {
        CustomerOrder order = OrderFixtures.seedOrder(orderRepository, orderLineRepository, 1L, "WIDGET-THRESHOLDS");
        try {
            page.navigate(baseUrl + "/swagger-ui/index.html");
            page.waitForSelector("#peekaboot-toolbar-host[data-pk-ready='true']");
            page.evaluate("id => fetch('/api/orders/' + id + '/report')", String.valueOf(order.getId()));
            toolbar.awaitMetrics("span");

            @SuppressWarnings("unchecked")
            List<String> classes = (List<String>) toolbar.evaluate(
                    "root => Array.from(root.querySelector('#pk-metrics .pk-stat__duration').classList)");
            assertThat(classes).containsExactly("pk-stat__duration");
        } finally {
            OrderFixtures.deleteOrder(orderRepository, orderLineRepository, order);
        }
    }

    /** The statistics query sleeps 80 ms, which the default 50 ms marks slow. */
    @Test
    void theOverlayItOpensColoursQueriesByTheConfiguredThreshold() {
        page.navigate(baseUrl + contextPath() + "/orders/stats");
        page.waitForSelector("#peekaboot-toolbar-host[data-pk-ready='true']");
        toolbar.awaitMetrics("quer");

        TraceOverlay opened = toolbar.openOverlay();
        opened.openTab("queries");
        opened.waitFor(".pk-query-meta");

        @SuppressWarnings("unchecked")
        List<String> rows = (List<String>)
                opened.evaluate("root => [...root.querySelectorAll('.pk-query-meta')].map(row => row.textContent)");
        assertThat(rows).isNotEmpty().allSatisfy(row -> assertThat(row).doesNotContain("SLOW"));
    }
}
