package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.deque.html.axecore.playwright.AxeBuilder;
import com.deque.html.axecore.results.Check;
import com.deque.html.axecore.results.Rule;
import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.ColorScheme;
import com.microsoft.playwright.options.RequestOptions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.integration.CallTargetSidecars;
import org.peekaboot.testingapp.integration.MessagingSidecars;
import org.peekaboot.testingapp.integration.ProfileServiceSidecar;
import org.peekaboot.testingapp.integration.StartsContainers;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * The Systems tab over the traffic of a real order, cart and person page against a real broker, MySQL,
 * Redis and go-httpbin. The tab's counters never reset, so the class has a context of its own and the idle
 * check runs before any traffic is sent.
 */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.messaging.enabled=true", "spring.cache.type=redis", "peekaboot.it.context=systems-tab"})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SystemsTabIT extends SeededPersonTestBase
        implements MessagingSidecars, ProfileServiceSidecar, CallTargetSidecars {

    private static final String SYSTEMS_TAB_READY = Dashboard.tabReadySelector("systems");

    private static final Pattern STORED_TRACES = Pattern.compile("in (\\d+) stored traces?");

    private static final List<String> WCAG_AA = List.of("wcag2a", "wcag2aa", "wcag21a", "wcag21aa");

    /** Once the class's traffic is in the stores: every system it touches has a stored trace, and the consumer has counted a message. */
    private static final String TRAFFIC_STORED = """
            systems => {
                const system = name => systems.outgoing.find(candidate => candidate.name === name);
                const stored = name => system(name) !== undefined && system(name).traffic.storedTraces > 0;
                return ['orders-db', 'inventory-db', 'Redis', 'Kafka', 'profile-service'].every(stored)
                    && system('shipping-service').traffic.errors > 0
                    && systems.incoming.brokers.some(broker => broker.traffic.calls > 0);
            }""";

    private static volatile boolean trafficSent;

    private static String outgoingRow(String name) {
        return "#systems-outgoing tr:has(.pk-systems__name:text-is('" + name + "'))";
    }

    private void sendTraffic() {
        synchronized (SystemsTabIT.class) {
            if (trafficSent) {
                return;
            }
            APIResponse placed = page.request()
                    .post(
                            baseUrl + "/api/orders",
                            RequestOptions.create().setData(Map.of("customerId", 1, "sku", "GADGET-2", "quantity", 1)));
            assertThat(placed.status())
                    .as("POST /api/orders answered %s", placed.text())
                    .isEqualTo(201);
            page.navigate(baseUrl + "/cart");
            page.navigate(baseUrl + "/persons/" + person.getId());
            awaitJson(
                    "/peekaboot/api/systems?window=run",
                    TRAFFIC_STORED,
                    "the traffic never reached the stores",
                    30_000);
            trafficSent = true;
        }
    }

    /** The rule and, per failed node, its target, markup and the checks' own words (colours and ratio for a contrast). */
    private static String describe(Rule rule) {
        return rule.getId()
                + rule.getNodes().stream()
                        .map(node -> " " + node.getTarget() + " " + node.getHtml() + " "
                                + node.getAny().stream().map(Check::getMessage).toList())
                        .toList();
    }

    private void openSystemsTab(String hash) {
        openDashboard(hash, SYSTEMS_TAB_READY);
        dashboard.awaitFadedIn("systems");
    }

    /** Nothing has called the shipping service yet and mail is not traced, so each row says why it has no numbers. */
    @Test
    @Order(1)
    void anIdleSystemSaysSo() {
        openSystemsTab("#systems");

        assertThat(page.textContent(outgoingRow("shipping-service") + " td.pk-table__num"))
                .isEqualTo("idle");
        assertThat(page.textContent(outgoingRow("SMTP " + MAILPIT.getHost()) + " td.pk-table__num"))
                .isEqualTo("no traced calls");
    }

    @Test
    @Order(2)
    void theTabShowsIncomingAndOutgoingTables() {
        sendTraffic();
        openSystemsTab("#systems");

        assertThat(page.locator("#systems-tab h2").allTextContents())
                .containsExactly("Incoming → this app", "This app → outgoing");
        assertThat(page.locator("#systems-outgoing .pk-systems__name").allTextContents())
                .contains("orders-db", "inventory-db", "Redis", "Kafka", "profile-service");
        assertThat(page.locator("#systems-incoming .pk-systems__name").allTextContents())
                .anySatisfy(name -> assertThat(name).matches("\\d+ routes?"))
                .contains("Kafka");
    }

    @Test
    @Order(3)
    void aCallCountOpensTheTracesTabOnThatSystem() {
        sendTraffic();
        openSystemsTab("#systems?window=run");
        Locator stored = page.locator(outgoingRow("inventory-db") + " a:has-text('stored trace')");
        Matcher count = STORED_TRACES.matcher(stored.textContent());
        assertThat(count.matches()).isTrue();
        int storedTraces = Integer.parseInt(count.group(1));

        stored.click();
        page.waitForSelector(Dashboard.TRACE_ITEM);

        assertThat(page.url()).contains("#traces?system=inventory-db&run=");
        assertThat(page.textContent("#traces-linked-filter")).contains("System inventory-db");
        assertThat(page.locator(Dashboard.TRACE_ITEM).count()).isEqualTo(storedTraces);
    }

    @Test
    @Order(4)
    void anErrorCountOpensTheFailedCalls() {
        sendTraffic();
        openSystemsTab("#systems?window=run");

        page.click(outgoingRow("shipping-service") + " a.pk-systems__errors");
        page.waitForSelector(Dashboard.TRACE_ITEM);

        assertThat(page.url()).contains("#traces?failedSystem=shipping-service&run=");
        assertThat(page.textContent("#traces-linked-filter")).contains("failed calls");
        assertThat(page.locator(Dashboard.TRACE_ITEM).count()).isPositive();
    }

    @Test
    @Order(5)
    void theWindowPickerAsksForThatWindow() {
        sendTraffic();
        openSystemsTab("#systems");

        page.waitForResponse(
                response -> response.url().contains("/api/systems?")
                        && response.url().contains("window=24h"),
                () -> page.selectOption("#systems-window", "24h"));

        assertThat(page.url()).endsWith("#systems?window=24h");
        // the summary follows the rendered response, which lands after the response itself
        page.waitForSelector("#systems-summary:has-text('last 24 hours')");

        openSystemsTab("#systems?window=run");

        page.waitForFunction("() => document.querySelector('#systems-window').value === 'run'");
    }

    /** A broker's row says where its brokers are and which cluster they form. */
    @Test
    @Order(7)
    void aKafkaRowNamesItsBootstrapServersAndCluster() {
        sendTraffic();
        openSystemsTab("#systems");

        assertThat(page.textContent(outgoingRow("Kafka") + " .pk-systems__detail"))
                .contains(KAFKA.getBootstrapServers())
                .contains("cluster ");
    }

    /** A run in the address that no longer exists is replaced by the running application, not left as an error. */
    @Test
    @Order(8)
    void aRunThatIsGoneFallsBackToTheRunningApplication() {
        sendTraffic();
        openSystemsTab("#systems?run=2020-01-01T00:00:00Z");

        assertThat(page.isVisible("#systems-outgoing table")).isTrue();
        assertThat(page.url()).endsWith("#systems");
    }

    /**
     * The dashboard's 30 s update asks for the tab's data again, which must not give a lookup that never settles ten
     * more refetches each time. The answers are the server's own with the names marked pending, and the page's clock
     * moves a second at a time over a hundred seconds: ten refetches and one request per update is all there may be.
     */
    @Test
    @Order(9)
    void anUpdateDoesNotRestartTheCappedRefetches() {
        sendTraffic();
        AtomicInteger asked = new AtomicInteger();
        AtomicInteger answered = new AtomicInteger();
        page.route("**/api/systems?*", route -> answerWithNamesPending(route, asked, answered));
        page.clock().install();
        openSystemsTab("#systems");

        for (int second = 0; second < 100; second++) {
            page.clock().runFor(1_000);
            // the page arms its next refetch once it has rendered an answer, which takes a moment of real time
            await().pollDelay(Duration.ofMillis(30))
                    .atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(answered).hasValue(asked.get()));
        }

        long updates = ((Number) page.evaluate("() => performance.now()")).longValue() / 30_000 + 1;
        assertThat(asked.get())
                .as("the first request, ten refetches, and one request per 30 s update (at most %d)", updates)
                .isBetween(11, (int) (11 + updates));
    }

    private static void answerWithNamesPending(Route route, AtomicInteger asked, AtomicInteger answered) {
        asked.incrementAndGet();
        APIResponse served = route.fetch();
        route.fulfill(new Route.FulfillOptions()
                .setResponse(served)
                .setBody(served.text().replace("\"namesPending\":false", "\"namesPending\":true")));
        answered.incrementAndGet();
    }

    @Test
    @Order(10)
    void theTabRendersInLightAndDark() {
        sendTraffic();
        // a fade this long is caught mid-way by any check that does not wait for the theme change to settle
        page.addInitScript("document.addEventListener('DOMContentLoaded', "
                + "() => document.documentElement.style.setProperty('--pk-transition', '1.5s ease'))");
        // a loaded machine delivers the scheme change late, after a check that only looks for running fades
        page.addInitScript("""
                const listen = MediaQueryList.prototype.addEventListener;
                MediaQueryList.prototype.addEventListener = function (type, listener) {
                    return listen.call(this, type, event => setTimeout(() => listener(event), 300));
                };""");
        for (ColorScheme scheme : List.of(ColorScheme.LIGHT, ColorScheme.DARK)) {
            emulateOsColorScheme(scheme);
            openSystemsTab("#systems");
            dashboard.awaitColorScheme(scheme, "systems");

            assertThat(page.isVisible("#systems-incoming table")).isTrue();
            assertThat(page.isVisible("#systems-outgoing table")).isTrue();
            assertThat(new AxeBuilder(page)
                            .include("#systems-tab")
                            .withTags(WCAG_AA)
                            .analyze()
                            .getViolations())
                    .as("axe-core violations on the Systems tab in %s", scheme)
                    .extracting(SystemsTabIT::describe)
                    .isEmpty();
        }
    }
}
