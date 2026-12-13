package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.options.RequestOptions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The nav is how a person running the app finds every scenario, so each entry must name the
 * target its scenario lives at, and every page the app renders must carry it.
 */
class NavigationIT extends SeededPersonTestBase {

    /** Every entry as "label -> target"; a form reads as its method, action and fields. */
    static final List<String> ENTRIES = List.of(
            "Persons -> /persons",
            "Orders (N+1, two datasources, outbound call) -> /orders",
            "Order statistics (slow query) -> /orders/stats",
            "Profile lookup -> /persons/1",
            "Slow profile lookup -> /persons/1?profile=slow",
            "Profile service down -> /persons/1?profile=unavailable",
            "Async enrichment -> /orders/enrich",
            "Failing async enrichment -> /orders/enrich?fail=true",
            "Nested async enrichment -> /orders/enrich?notify=true",
            "Logged error, page still 200 -> /persons?error=true",
            "Exception, error page -> /boom",
            "Forward (nested dispatch) -> /people",
            "Slow report (JSON) -> /api/orders/1/report",
            "Place order -> post /orders customerId=1&sku=WIDGET-1&quantity=1",
            "Order unknown product (400) -> post /orders customerId=1&sku=NO-SUCH-PRODUCT&quantity=1",
            "Order more than in stock (409) -> post /orders customerId=1&sku=GADGET-1&quantity=100000",
            "Restock all products (JDBC batch) -> post /inventory/restock",
            "Peekaboot dashboard -> /peekaboot",
            "Swagger UI -> /swagger-ui.html");

    /** Spelled out from the catalogue's table, so a typo in the catalogue shows. */
    static final List<String> CARDS = List.of(
            "place-order -> POST /api/orders {\"customerId\":1,\"sku\":\"WIDGET-1\",\"quantity\":1}",
            "orders -> GET /orders | page /orders",
            "order-stats -> GET /orders/stats | page /orders/stats",
            "restock -> POST /api/inventory/restock",
            "person-detail -> GET /persons/1",
            "edit-person -> page /persons/1/edit",
            "profile-lookup -> GET /persons/1 | page /persons/1",
            "profile-slow -> GET /persons/1?profile=slow | page /persons/1?profile=slow",
            "profile-down -> GET /persons/1?profile=unavailable | page /persons/1?profile=unavailable",
            "enrich -> GET /orders/enrich",
            "enrich-fail -> GET /orders/enrich?fail=true",
            "enrich-notify -> GET /orders/enrich?notify=true",
            "logged-error -> GET /persons?error=true | page /persons?error=true",
            "boom -> GET /boom | page /boom",
            "partner-feed-import -> GET /orders/import",
            "unknown-product -> POST /api/orders {\"customerId\":1,\"sku\":\"NO-SUCH-PRODUCT\",\"quantity\":1}",
            "out-of-stock -> POST /api/orders {\"customerId\":1,\"sku\":\"GADGET-1\",\"quantity\":100000}",
            "forward -> GET /people | page /people",
            "slow-report -> GET /api/orders/1/report",
            "json-vs-view -> GET /api/person/all | page /persons",
            "order-reconciler -> latest SCHEDULED_JOB orderReconciler.reconcileOrders",
            "failing-job -> latest SCHEDULED_JOB scheduler.fixedDelay",
            "job-logs-error -> latest SCHEDULED_JOB scheduler.fixedRate");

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

    private static final String DESCRIBE_ENTRIES = DemoNav.mapEntries("""
            entry.tagName === 'A'
                ? entry.textContent.trim() + ' -> ' + %1$s
                : entry.querySelector('button').textContent.trim() + ' -> '
                    + [entry.method, %1$s, new URLSearchParams(new FormData(entry)).toString()]
                        .filter(Boolean).join(' ')
            """.formatted(DemoNav.TARGET));

    private static final String DESCRIBE_FORMS = """
            () => [...document.querySelectorAll('#demo-nav form')]
                .map(form => [form.getAttribute('action'), new URLSearchParams(new FormData(form)).toString()])
            """;

    @Test
    void everyCardNamesItsScenariosTarget() {
        page.navigate(baseUrl + "/");

        assertThat(cards()).containsExactlyElementsOf(CARDS);
    }

    @Test
    void everyEntryNamesItsScenariosTarget() {
        page.navigate(baseUrl + "/persons");

        assertThat(entries()).containsExactlyElementsOf(ENTRIES);
    }

    @Test
    void everyPageTheAppRendersCarriesTheNav() {
        for (String path : List.of(
                "/persons",
                "/orders",
                "/orders/stats",
                "/persons/" + person.getId(),
                "/persons/" + person.getId() + "/edit")) {
            page.navigate(baseUrl + path);

            assertThat(entries()).as("the nav on %s", path).hasSize(ENTRIES.size());
        }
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
    void everyOtherNavLinkAnswersOk() {
        for (String path : List.of("/persons", "/peekaboot", "/swagger-ui.html")) {
            assertThat(page.request().get(baseUrl + path).status())
                    .as("GET %s, redirects followed", path)
                    .isEqualTo(200);
        }
    }

    @Test
    void everyFormAnswersWithItsScenariosStatus() {
        page.navigate(baseUrl + "/persons");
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

        assertThat(statuses).containsExactly(302, 400, 409, 302);
    }

    @SuppressWarnings("unchecked")
    private List<String> cards() {
        return (List<String>) page.evaluate(ScenarioHub.DESCRIBE_CARDS);
    }

    @SuppressWarnings("unchecked")
    private List<String> entries() {
        return (List<String>) page.evaluate(DESCRIBE_ENTRIES);
    }
}
