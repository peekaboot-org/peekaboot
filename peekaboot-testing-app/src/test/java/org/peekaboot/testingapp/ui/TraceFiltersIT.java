package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.AriaRole;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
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

class TraceFiltersIT extends PlaywrightTestBase {

    /** The observed datasource - a connection acquired on it outside any traced work starts a pool trace. */
    @Autowired
    private DataSource dataSource;

    @Autowired
    private CartLineRepository cartLines;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    @Autowired
    private InventoryRepository inventoryRepository;

    private static final Pattern ROOT_ACTION_TYPE_PARAM = Pattern.compile("[?&]rootActionType=([^&]*)");

    /** A root action type's own chip in the traces filter row, as opposed to the exclusion box beside them. */
    private static final String TRACE_TYPE_CHIP = "#traces-filter input[name='type']";

    private static final String MAINTENANCE_EXCLUSION = "#traces-filter-exclude-maintenance";

    private static final String MAINTENANCE_ROW_ICON = "#traces-list .pk-trace-item__icon[aria-label='Maintenance']";

    /**
     * A deep link into the traces tab must restore the bucket and type filter controls
     * from the URL, not just land on the traces tab - a filtered traces URL is meant to
     * be shareable/bookmarkable.
     */
    @Test
    void deepLinkRestoresTheTracesBucketAndTypeFilter() {
        openDashboard(
                "#traces?bucket=errors&type=SCHEDULED_JOB",
                "#traces-bucket .pk-btn[data-bucket='errors'][aria-pressed='true']");

        assertThat(page.getAttribute("#traces-bucket .pk-btn[data-bucket='all']", "aria-pressed"))
                .isEqualTo("false");
        assertThat(page.getAttribute("#traces-bucket .pk-btn[data-bucket='errors']", "aria-pressed"))
                .isEqualTo("true");

        assertThat(checkedTypeChips()).containsExactly("SCHEDULED_JOB");
    }

    /**
     * Every URL-sourced filter value traces.js reads is validated, "bucket" included: seeding
     * currentBucket='bogus' verbatim from "#traces?bucket=bogus" would hit the backend with it
     * and (on an empty result) render BUCKET_EMPTY_MESSAGES's literal "undefined" as the
     * empty-state text, since no such key exists. filterFromUrl falls back to 'all' for
     * anything not in BUCKET_EMPTY_MESSAGES's own key set - proven here
     * by the bucket strip itself: an unvalidated 'bogus' would match none of the three real
     * bucket buttons, leaving all three unpressed, where the fallback leaves "All" pressed.
     */
    @Test
    void bogusBucketInTheUrlFallsBackToAllInsteadOfHittingTheBackendWithIt() {
        String traceId = seedAnHttpTrace();
        openDashboard("#traces?bucket=bogus", Dashboard.traceItem(traceId));

        assertThat(page.getAttribute("#traces-bucket .pk-btn[data-bucket='all']", "aria-pressed"))
                .isEqualTo("true");
        assertThat(page.getAttribute("#traces-bucket .pk-btn[data-bucket='errors']", "aria-pressed"))
                .isEqualTo("false");
        assertThat(page.getAttribute("#traces-bucket .pk-btn[data-bucket='slow']", "aria-pressed"))
                .isEqualTo("false");
    }

    /**
     * A stale or hand-edited "type" param the backend does not know is refused there, so the
     * tab must drop it before asking, or the list fails to load. The corrected URL is part
     * of the contract: a link must never say "type=FOO" over a list that shows the default view.
     */
    @Test
    void aTracesDeepLinkWithAnUnknownTypeFallsBackToTheDefaultFilter() {
        openDashboard("#traces?type=FOO", Dashboard.tabReadySelector("traces"));

        assertThat(page.isVisible("#traces-active-filter")).isFalse();
        assertThat(checkedTypeChips()).isEmpty();
        assertThat(page.url()).endsWith("#traces");
    }

    /** Maintenance is an exclusion, not a type chip, so a link naming it as a type falls back the same way. */
    @Test
    void aTracesDeepLinkNamingMaintenanceAsATypeFallsBackToTheDefaultFilter() {
        openDashboard("#traces?type=MAINTENANCE", Dashboard.tabReadySelector("traces"));

        assertThat(page.isVisible("#traces-active-filter")).isFalse();
        assertThat(page.isChecked(MAINTENANCE_EXCLUSION)).isTrue();
        assertThat(page.url()).endsWith("#traces");
    }

    /** The backend folds the type's case; a lower-case link selects the same chip an upper-case one does. */
    @Test
    void aTracesDeepLinkTypeIsCaseInsensitive() {
        openDashboard("#traces?type=scheduled_job", Dashboard.tabReadySelector("traces"));

        assertThat(checkedTypeChips()).containsExactly("SCHEDULED_JOB");
        assertThat(page.url()).endsWith("#traces?type=SCHEDULED_JOB");
    }

    /**
     * The scheduled-tasks "view traces" link pre-filters the Traces tab to that
     * scheduler's own SCHEDULED_JOB traces (rootActionType + rootOperation): a plain
     * "#traces?type=...&op=..." href the hash router lands on, restored by traces.js's own
     * URL reconciliation. Proves the link actually arrives filtered, not just that it
     * switches tabs, and that the banner names the target the way the task row did.
     */
    @Test
    void schedulerTracesLinkArrivesFiltered() {
        openDashboard();
        dashboard.openTab("scheduled-tasks");
        page.click("#scheduled-tasks-groups .pk-group__header");
        page.waitForSelector(".pk-task__traces-link");
        String taskTarget = page.textContent("#scheduled-tasks-groups .pk-task__target");

        page.click(".pk-task__traces-link");
        page.waitForSelector("#traces-tab.active");
        page.waitForFunction("() => !document.getElementById('traces-active-filter').classList.contains('hidden')");

        assertThat(taskTarget).as("the row shows class and method").contains(".");
        assertThat(page.textContent("#traces-active-filter")).contains("Type:").contains("Target: " + taskTarget);
        assertThat(page.isChecked(TRACE_TYPE_CHIP + "[value='SCHEDULED_JOB']")).isTrue();
    }

    /**
     * Maintenance traces sit in the store but not in the default view: with the
     * exclusion ticked and no type chosen, traces.js names no type in its request and the
     * backend answers with the default view. Maintenance has no type chip of its own;
     * unticking its exclusion asks for every type and lands in the URL, so the revealed
     * view stays shareable.
     */
    @Test
    void maintenanceTracesAreExcludedByDefaultAndRevealedByUntickingTheirExclusion() throws SQLException {
        // What HikariCP maintenance does: acquire a pooled connection outside any traced
        // work, yielding a standalone MAINTENANCE trace.
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.isValid(1)).isTrue();
        }
        // the connection trace is the one the default view must hide, so the list needs a
        // trace of this test's own to render before the absence means anything
        String httpTraceId = seedAnHttpTrace();

        openDashboard();
        Response defaultResponse = page.waitForResponse(
                response -> response.url().contains("/api/traces?"), () -> page.click(Dashboard.tabButton("traces")));
        assertThat(rootActionTypeOf(defaultResponse)).isNull();
        dashboard.awaitListedTrace(httpTraceId);
        assertThat(page.locator(MAINTENANCE_ROW_ICON).count()).isZero();
        assertThat(page.isChecked(MAINTENANCE_EXCLUSION)).isTrue();
        assertThat(page.locator(TRACE_TYPE_CHIP + "[value='MAINTENANCE']").count())
                .isZero();

        Response revealedResponse = page.waitForResponse(
                response -> response.url().contains("/api/traces?"), () -> page.uncheck(MAINTENANCE_EXCLUSION));

        assertThat(rootActionTypeOf(revealedResponse)).isEqualTo("*");
        assertThat(page.url()).endsWith("#traces?excluded=none");
        page.waitForSelector(MAINTENANCE_ROW_ICON);
    }

    /**
     * With a type chosen, unticking the exclusion adds maintenance traces to that type rather than
     * replacing it, and Clear filter restores the exclusion along with everything else.
     */
    @Test
    void untickingTheMaintenanceExclusionAddsItToTheChosenTypes() {
        openDashboard();
        page.waitForResponse(
                response -> response.url().contains("/api/traces?"), () -> page.click(Dashboard.tabButton("traces")));
        page.waitForResponse(
                response -> response.url().contains("/api/traces?"),
                () -> page.check(TRACE_TYPE_CHIP + "[value='HTTP_REQUEST']"));

        Response combinedResponse = page.waitForResponse(
                response -> response.url().contains("/api/traces?"), () -> page.uncheck(MAINTENANCE_EXCLUSION));

        assertThat(rootActionTypeOf(combinedResponse)).isEqualTo("HTTP_REQUEST,MAINTENANCE");
        assertThat(page.url()).endsWith("#traces?type=HTTP_REQUEST&excluded=none");
        // the banner follows the rendered response, which lands after the response itself
        page.waitForFunction(
                "() => document.querySelector('#traces-active-filter').textContent.includes('Maintenance included')");
        assertThat(page.textContent("#traces-active-filter"))
                .contains("Type: HTTP |")
                .contains("Maintenance included");

        Response clearedResponse = page.waitForResponse(
                response -> response.url().contains("/api/traces?"), () -> page.click("#traces-filter-clear"));

        assertThat(rootActionTypeOf(clearedResponse)).isNull();
        assertThat(page.isChecked(MAINTENANCE_EXCLUSION)).isTrue();
        assertThat(page.isChecked(TRACE_TYPE_CHIP + "[value='HTTP_REQUEST']")).isFalse();
        assertThat(page.url()).endsWith("#traces");
    }

    /** A shared link with the exclusion lifted arrives with the box unticked and every type asked for. */
    @Test
    void deepLinkRestoresTheLiftedMaintenanceExclusion() {
        Response listing = page.waitForResponse(
                response -> response.url().contains("/api/traces?"),
                () -> page.navigate(dashboardUrl("#traces?excluded=none")));

        assertThat(rootActionTypeOf(listing)).isEqualTo("*");
        page.waitForFunction("() => !document.getElementById('traces-active-filter').classList.contains('hidden')");
        assertThat(page.isChecked(MAINTENANCE_EXCLUSION)).isFalse();
        assertThat(page.url()).endsWith("#traces?excluded=none");
    }

    /**
     * The link the Systems tab makes: "#traces?system=...&run=..." lists only the traces that called
     * that system, shows the filter as one chip and drops the keys with the chip's close button.
     * The person page never touches the inventory database, the checkout does.
     */
    @Test
    @ResourceLock(OrderFixtures.CART)
    void aLinkedSystemFilterDeepLinkListsOnlyThatSystemsTraces() {
        String personsTraceId = seedAnHttpTrace();
        List<CartLine> cart = OrderFixtures.fillCart(cartLines);
        try {
            page.navigate(baseUrl + contextPath() + "/checkout");
            page.click("#pay-form button[type=submit]");
            page.waitForURL(baseUrl + contextPath() + "/checkout/*?via=*");
            String reference = page.url().replaceAll(".*/checkout/([^?]*)\\?.*", "$1");
            try {
                String checkoutTraceId = assertViaNamesThePostTo("/checkout");
                String run = awaitTrace(checkoutTraceId, ROOT_SPAN_EXPORTED)
                        .path("summary")
                        .path("run")
                        .asString();

                openDashboard("#traces?system=inventory-db&run=" + run, Dashboard.traceItem(checkoutTraceId));

                assertThat(page.locator(Dashboard.traceItem(personsTraceId)).count())
                        .as("a trace that never called the system")
                        .isZero();
                assertThat(page.textContent("#traces-linked-filter")).contains("System inventory-db");
                assertThat(page.url()).contains("#traces?system=inventory-db&run=");
                assertThat(page.getAttribute("#traces-linked-filter-clear", "aria-label"))
                        .as("a name of its own, beside the button that clears every filter")
                        .isEqualTo("Clear linked filter");

                page.click("#traces-linked-filter-clear");

                dashboard.awaitListedTrace(personsTraceId);
                assertThat(page.isHidden("#traces-linked-filter")).isTrue();
                assertThat(page.url()).endsWith("#traces");
            } finally {
                removeOrder(reference);
            }
        } finally {
            cartLines.deleteAll(cart);
        }
    }

    private void removeOrder(String reference) {
        CustomerOrder order = orderRepository.findByReference(reference).orElseThrow();
        orderLineRepository
                .findByOrderId(order.getId())
                .forEach(line -> inventoryRepository.addStock(line.getSku(), line.getQuantity()));
        OrderFixtures.deleteOrder(orderRepository, orderLineRepository, order);
    }

    /** Each chip shows its type's icon, kept out of the accessible name its label already gives. */
    @Test
    void traceFilterChipsShowTheirTypeIcon() {
        String httpIcon = (String) importModule("shared/root-actions.js", "m.rootActionIcon('HTTP_REQUEST')");
        String maintenanceIcon = (String) importModule("shared/root-actions.js", "m.rootActionIcon('MAINTENANCE')");

        openDashboard();
        dashboard.openTab("traces");
        page.waitForSelector(MAINTENANCE_EXCLUSION);

        assertThat(page.textContent(
                        "#traces-filter label:has(input[name='type'][value='HTTP_REQUEST']) [aria-hidden='true']"))
                .isEqualTo(httpIcon);
        assertThat(page.textContent("#traces-filter label:has(" + MAINTENANCE_EXCLUSION + ") [aria-hidden='true']"))
                .isEqualTo(maintenanceIcon);
        assertThat(page.getByRole(
                                AriaRole.CHECKBOX,
                                new Page.GetByRoleOptions().setName("HTTP").setExact(true))
                        .count())
                .isOne();
    }

    /**
     * Every type chip and the exclusion share one line on a desktop viewport. Clear filter
     * sits in the active-filter banner instead, which is what leaves the row room.
     */
    @Test
    void traceFilterRowFitsOneLineOnADesktopViewport() {
        page.setViewportSize(1280, 900);
        openDashboard();
        dashboard.openTab("traces");
        page.waitForResponse(
                response -> response.url().contains("/api/traces?"),
                () -> page.check(TRACE_TYPE_CHIP + "[value='HTTP_REQUEST']"));
        page.waitForSelector("#traces-active-filter:not(.hidden) #traces-filter-clear");

        @SuppressWarnings("unchecked")
        List<Number> bottoms = (List<Number>) page.evaluate("() => [...document.querySelectorAll("
                + "'#traces-filter > :not(.hidden), #traces-filter-excluded > *')]"
                + ".map(el => el.getBoundingClientRect().bottom)");
        double firstBottom = bottoms.getFirst().doubleValue();
        assertThat(bottoms)
                .as("every control's bottom edge on the first control's line")
                .allSatisfy(bottom -> assertThat(bottom.doubleValue()).isLessThan(firstBottom + 12));
    }

    /** The values of the type chips the filter row has ticked. */
    @SuppressWarnings("unchecked")
    private List<String> checkedTypeChips() {
        return (List<String>) page.evaluate(
                "chip => [...document.querySelectorAll(chip + ':checked')].map(cb => cb.value)", TRACE_TYPE_CHIP);
    }

    /** The type names traces.js asked the listing endpoint for, or null when it named none. */
    private static String rootActionTypeOf(Response listing) {
        Matcher matcher = ROOT_ACTION_TYPE_PARAM.matcher(listing.url());
        return matcher.find() ? URLDecoder.decode(matcher.group(1), StandardCharsets.UTF_8) : null;
    }
}
