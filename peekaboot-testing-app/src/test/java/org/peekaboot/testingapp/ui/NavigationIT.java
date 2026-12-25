package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.options.RequestOptions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.integration.TrackingFixtures;
import org.peekaboot.testingapp.repository.TrackingEventRepository;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The hub cards are how a person running the app finds every scenario, so each card must name
 * the target its scenario lives at, and every page the app renders must carry its scenario's banner.
 */
class NavigationIT extends SeededPersonTestBase {

    /** Spelled out from the catalogue's table, so a typo in the catalogue shows. */
    static final List<String> CARDS = List.of(
            "place-order -> POST /api/orders {\"customerId\":1,\"sku\":\"WIDGET-1\",\"quantity\":1}",
            "orders -> GET /orders | page /orders",
            "order-stats -> GET /orders/stats | page /orders/stats",
            "restock -> POST /api/inventory/restock",
            "person-detail -> GET /persons/1",
            "edit-person -> page /persons/1/edit",
            "checkout -> POST /api/checkout | page /checkout",
            "tracking -> page /tracking/PB-4711-2093",
            "profile-lookup -> GET /persons/1 | page /persons/1",
            "profile-slow -> GET /persons/1?profile=slow | page /persons/1?profile=slow",
            "profile-down -> GET /persons/1?profile=unavailable | page /persons/1?profile=unavailable",
            "cart -> page /cart",
            "enrich -> GET /orders/enrich",
            "enrich-fail -> GET /orders/enrich?fail=true",
            "enrich-notify -> GET /orders/enrich?notify=true",
            "logged-error -> GET /persons?error=true | page /persons?error=true",
            "boom -> GET /boom | page /boom",
            "partner-feed-import -> GET /orders/import",
            "unknown-product -> POST /api/orders {\"customerId\":1,\"sku\":\"NO-SUCH-PRODUCT\",\"quantity\":1}",
            "out-of-stock -> POST /api/orders {\"customerId\":1,\"sku\":\"GADGET-1\",\"quantity\":100000}",
            "goods-receipt -> POST /goods-receipts?sku=WIDGET-1&quantity=24"
                    + "&deliveryNote=Two+pallets+from+the+Tuesday+truck,+one+corner+damaged | page /goods-receipts",
            "forward -> GET /people | page /people",
            "slow-report -> GET /api/orders/1/report",
            "json-vs-view -> GET /api/person/all | page /persons",
            "order-reconciler -> latest SCHEDULED_JOB orderReconciler.reconcileOrders",
            "failing-job -> latest SCHEDULED_JOB scheduler.fixedDelay",
            "job-logs-error -> latest SCHEDULED_JOB scheduler.fixedRate");

    /** The cards the hub adds after the async ones where {@code app.messaging.enabled} is on. */
    static final List<String> MESSAGING_CARDS = List.of(
            "partner-message -> POST /api/messages/partner",
            "poison-message -> POST /api/messages/poison",
            "return -> page /returns/new?order=PK-1003");

    /** The scenarios that need no Flyway seed and log nothing by design. */
    private static final List<String> SEED_FREE_QUIET_SCENARIOS = List.of(
            "place-order",
            "orders",
            "order-stats",
            "restock",
            "enrich",
            "enrich-notify",
            "unknown-product",
            "out-of-stock",
            "forward",
            "json-vs-view");

    @Autowired
    private ScenarioCatalogue catalogue;

    @Autowired
    private TrackingEventRepository trackingEvents;

    private static final String DESCRIBE_FORMS = """
            () => [...document.querySelectorAll('#place-order-form, #restock-form')]
                .map(form => [form.getAttribute('action'), new URLSearchParams(new FormData(form)).toString()])
            """;

    @Test
    void everyCardNamesItsScenariosTarget() {
        page.navigate(baseUrl + "/");

        assertThat(ScenarioHub.describeCards(page)).containsExactlyElementsOf(CARDS);
    }

    @Test
    void everyPageTheAppRendersCarriesItsScenariosBanner() {
        String id = String.valueOf(person.getId());
        TrackingFixtures.seedParcel(trackingEvents);
        Map<String, String> scenarioIdByPath = new LinkedHashMap<>();
        scenarioIdByPath.put("/persons", "json-vs-view");
        scenarioIdByPath.put("/persons?error=true", "logged-error");
        scenarioIdByPath.put("/people", "forward");
        scenarioIdByPath.put("/persons/" + id, "profile-lookup");
        scenarioIdByPath.put("/persons/" + id + "?profile=slow", "profile-slow");
        scenarioIdByPath.put("/persons/" + id + "/edit", "edit-person");
        scenarioIdByPath.put("/orders", "orders");
        scenarioIdByPath.put("/orders/stats", "order-stats");
        scenarioIdByPath.put("/checkout", "checkout");
        scenarioIdByPath.put("/cart", "cart");
        scenarioIdByPath.put("/tracking/PB-4711-2093", "tracking");

        scenarioIdByPath.forEach((path, scenarioId) -> {
            page.navigate(baseUrl + path);

            assertThat(page.textContent("#scenario-banner .banner__title"))
                    .as("the banner on %s", path)
                    .isEqualTo(catalogue.byId(scenarioId).orElseThrow().title());
        });
    }

    /**
     * Only the scenarios that need no Flyway seed, a profile service or a log line on purpose. The
     * seeded, outbound, error, background and logging ones are asserted, logs included, by
     * PersonPagesIT, ProfileLookupTraceIT, OrderTraceCaptureIT, LogCaptureIT and AsyncTraceCaptureIT.
     */
    @Test
    void everySeedFreeQuietScenarioAnswersItsExpectedStatus() {
        for (String id : SEED_FREE_QUIET_SCENARIOS) {
            Scenario.Run run = catalogue.byId(id).orElseThrow().run();
            RequestOptions options = RequestOptions.create().setMethod(run.method());
            if (run.jsonBody() != null) {
                options.setHeader("Content-Type", "application/json").setData(run.jsonBody());
            }

            assertThat(page.request().fetch(baseUrl + run.path(), options).status())
                    .as("%s %s, redirects followed", run.method(), run.path())
                    .isEqualTo(run.expectedStatus());
        }
    }

    @Test
    void everyHubHeaderAndBannerLinkAnswersOk() {
        page.navigate(baseUrl + "/");
        List<String> hubLinks = hrefsOf("#scenario-hub header a");
        page.navigate(baseUrl + "/persons");
        List<String> bannerLinks = hrefsOf("#scenario-banner .banner__hub");

        assertThat(hubLinks).hasSize(2);
        assertThat(bannerLinks).hasSize(1);
        for (String href :
                Stream.concat(hubLinks.stream(), bannerLinks.stream()).toList()) {
            assertThat(page.request().get(baseUrl + href).status())
                    .as("GET %s, redirects followed", href)
                    .isEqualTo(200);
        }
    }

    @Test
    void everyOrdersPageFormAnswersWithItsStatus() {
        page.navigate(baseUrl + "/orders");
        @SuppressWarnings("unchecked")
        List<List<String>> forms = (List<List<String>>) page.evaluate(DESCRIBE_FORMS);

        List<Integer> statuses = forms.stream()
                .map(form -> page.request()
                        .post(
                                baseUrl + form.get(0),
                                RequestOptions.create()
                                        .setHeader("Content-Type", "application/x-www-form-urlencoded")
                                        .setData(form.get(1))
                                        .setMaxRedirects(0))
                        .status())
                .toList();

        assertThat(statuses).containsExactly(302, 302);
    }

    @SuppressWarnings("unchecked")
    private List<String> hrefsOf(String selector) {
        return (List<String>) page.evaluate(
                "selector => [...document.querySelectorAll(selector)].map(link => link.getAttribute('href'))",
                selector);
    }
}
