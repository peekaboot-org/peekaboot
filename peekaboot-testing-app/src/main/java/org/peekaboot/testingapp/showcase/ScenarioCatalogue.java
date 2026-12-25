package org.peekaboot.testingapp.showcase;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.peekaboot.testingapp.messaging.OrderTopics;
import org.peekaboot.testingapp.showcase.Scenario.Focus;
import org.peekaboot.testingapp.showcase.Scenario.LatestRun;
import org.peekaboot.testingapp.showcase.Scenario.Page;
import org.peekaboot.testingapp.showcase.Scenario.Run;
import org.peekaboot.testingapp.showcase.Scenario.TraceSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.util.pattern.PathPatternParser;

/** The demo's scenarios in display order: the one source the hub cards and the page banners render. */
@Component
public class ScenarioCatalogue {

    private static final String ORDER_JSON = "{\"customerId\":1,\"sku\":\"%s\",\"quantity\":%d}";

    private static final List<Scenario> AFTER_PLACE_ORDER = List.of(
            new Scenario(
                    "orders",
                    Theme.DATABASE,
                    "Orders: N+1 across two databases",
                    "Loads all orders, then queries three more times per order and once per product on the inventory database; Redis answers those lookups for 30 s after. On a first load the Queries tab flags the repeated query and shows both pools.",
                    List.of("Queries", "N+1", "Two datasources"),
                    get("/orders"),
                    page("/orders", "/orders", Map.of()),
                    focus("issue:REPEATED_QUERY", "queries"),
                    null),
            new Scenario(
                    "order-stats",
                    Theme.DATABASE,
                    "Order statistics: a slow query",
                    "Counts orders per status with a query that waits 80 ms, past the 50 ms threshold. The Queries tab marks it as slow.",
                    List.of("Queries", "Slow query"),
                    get("/orders/stats"),
                    page("/orders/stats", "/orders/stats", Map.of()),
                    focus("issue:SLOW_QUERY", "queries"),
                    null),
            new Scenario(
                    "restock",
                    Theme.DATABASE,
                    "Restock in one JDBC batch",
                    "Resets all seven stock rows in a single batch update. The Queries tab shows one statement with seven parameter sets.",
                    List.of("Queries", "JDBC batch"),
                    post("/api/inventory/restock", null, 204),
                    null,
                    focus("", "queries"),
                    null),
            new Scenario(
                    "person-detail",
                    Theme.DATABASE,
                    "Person lookup with a bind parameter",
                    "Looks one person up through an observed service method. The Queries tab shows the statement with its single bind parameter.",
                    List.of("Queries", "Bind parameters"),
                    get("/persons/1"),
                    null,
                    focus("", "queries"),
                    null),
            new Scenario(
                    "edit-person",
                    Theme.DATABASE,
                    "Edit a person: change a field, get one UPDATE",
                    "Saving changed values makes Hibernate flush one UPDATE with four bind parameters; a save with nothing changed issues none.",
                    List.of("Queries", "Hibernate"),
                    null,
                    page("/persons/1/edit", "/persons/{id}/edit", Map.of()),
                    focus("", "queries"),
                    null),
            new Scenario(
                    "checkout",
                    Theme.DATABASE,
                    "Checkout: paying inside the transaction",
                    "Calls the payment service inside the transaction that writes the order. Both databases' connections stay taken until it answers, which the Spans tab shows around the CLIENT span.",
                    List.of("Transactions", "Connections", "Outbound HTTP"),
                    post("/api/checkout", null, 201),
                    page("/checkout", "/checkout/{*reference}", Map.of()),
                    focus("", "spans"),
                    null),
            new Scenario(
                    "tracking",
                    Theme.DATABASE,
                    "Tracking: a parcel's history",
                    "Looks a parcel's events up in a table with no index on the parcel number. Under profile large-data, which fills it with millions of rows, the missing index shows: the query reads them all to keep six.",
                    List.of("Queries", "Bind parameters"),
                    null,
                    page("/tracking/PB-4711-2093", "/tracking/{parcelNumber}", Map.of()),
                    focus("", "queries"),
                    null),
            new Scenario(
                    "profile-lookup",
                    Theme.OUTBOUND_HTTP,
                    "Profile lookup over HTTP",
                    "The person page calls a profile service and shows the traceparent header it received. The CLIENT span in the trace carries the URL and shares the page's trace id.",
                    List.of("Outbound HTTP", "Trace propagation"),
                    get("/persons/1"),
                    page("/persons/1", "/persons/{id}", Map.of()),
                    focus("tag:client.name", "spans"),
                    null),
            new Scenario(
                    "profile-slow",
                    Theme.OUTBOUND_HTTP,
                    "A slow profile service",
                    "The profile call takes 1.2 seconds, which puts the request in the Slow bucket. The CLIENT span shows where the time went.",
                    List.of("Outbound HTTP", "Slow bucket"),
                    get("/persons/1?profile=slow"),
                    page("/persons/1?profile=slow", "/persons/{id}", Map.of("profile", "slow")),
                    focus("tag:client.name", "spans"),
                    null),
            new Scenario(
                    "profile-down",
                    Theme.OUTBOUND_HTTP,
                    "Profile service down",
                    "The profile call gets a 503, so its CLIENT span fails and the client logs a warning. The page still renders and says the section is unreachable.",
                    List.of("Outbound HTTP", "Failed span", "Logs"),
                    get("/persons/1?profile=unavailable"),
                    page("/persons/1?profile=unavailable", "/persons/{id}", Map.of("profile", "unavailable")),
                    focus("cause|tag:client.name", "logs"),
                    null),
            new Scenario(
                    "cart",
                    Theme.OUTBOUND_HTTP,
                    "Cart: retrying a dead shipping service",
                    "The cart asks a shipping service four times, 300 ms apart, and every call gets a 503. The four failed CLIENT spans put the trace in Errors, and a single warning is all the log says.",
                    List.of("Outbound HTTP", "Retries", "Failed span"),
                    null,
                    page("/cart", "/cart", Map.of()),
                    focus("tag:client.name", "spans"),
                    null),
            new Scenario(
                    "enrich",
                    Theme.ASYNC,
                    "Background enrichment",
                    "Hands the work to a task executor and answers at once. The trace holds an async task span that outlives the request.",
                    List.of("Async", "Context propagation"),
                    get("/orders/enrich"),
                    null,
                    focus("async", "spans"),
                    null),
            new Scenario(
                    "enrich-fail",
                    Theme.ASYNC,
                    "A failing background task",
                    "The background task throws, so its async task span fails and the trace lands in Errors. The exception is still logged at ERROR.",
                    List.of("Async", "Errors", "Logs"),
                    get("/orders/enrich?fail=true"),
                    null,
                    focus("cause|async", "logs"),
                    null),
            new Scenario(
                    "enrich-notify",
                    Theme.ASYNC,
                    "Background work that starts more",
                    "The task hands a notification to a task of its own, which runs longer than the one that started it. The Traces tab lists one Async Task row that lasts until the nested task ends.",
                    List.of("Async", "Nested tasks"),
                    get("/orders/enrich?notify=true"),
                    null,
                    focus("async", "spans"),
                    null),
            new Scenario(
                    "partner-message",
                    Theme.MESSAGING,
                    "A message from a partner system",
                    "A partner system without tracing sends an order to Kafka, so its consumer starts a trace of its own. The answer names that trace, which the Traces tab lists as Messaging.",
                    List.of("Kafka", "Consumer trace"),
                    post("/api/messages/partner", null, 200, TraceSource.RESPONSE_BODY),
                    null,
                    focus("kind:CONSUMER", "logs"),
                    null),
            new Scenario(
                    "poison-message",
                    Theme.MESSAGING,
                    "A message nobody can process",
                    "Publishes an order the consumer fails on, so it retries twice and then dead-letters it. All three attempts and the dead-letter publish sit in one failed trace, with the stack trace in Logs.",
                    List.of("Kafka", "Errors", "Dead letter"),
                    post("/api/messages/poison", null, 202),
                    null,
                    focus("name:" + OrderTopics.ORDERS_PLACED_DLT + "|cause|kind:CONSUMER", "logs"),
                    null),
            new Scenario(
                    "return",
                    Theme.MESSAGING,
                    "A return whose refund fails later",
                    "Confirms a return at once and leaves the refund to a Kafka consumer. Order PK-1003 was never paid, so all three attempts fail and the message is dead-lettered, which the Logs tab of the request's trace shows.",
                    List.of("Kafka", "Errors", "Dead letter", "Logs"),
                    null,
                    page("/returns/new?order=PK-1003", "/returns/{*path}", Map.of()),
                    focus("", "logs"),
                    null),
            new Scenario(
                    "logged-error",
                    Theme.FAILURES,
                    "Logged error, page still 200",
                    "The handler logs an ERROR of its own and still renders the list. The trace's logs sit on two different spans, so the overlay offers per-span navigation.",
                    List.of("Logs", "Error badge"),
                    get("/persons?error=true"),
                    page("/persons?error=true", "/persons", Map.of("error", "true")),
                    focus("cause", "logs"),
                    null),
            new Scenario(
                    "boom",
                    Theme.FAILURES,
                    "An exception and the error page",
                    "Always throws. The error dispatch renders Peekaboot's error page with the bar for the failed request, and the trace lands in Errors.",
                    List.of("Errors", "Error page"),
                    get("/boom", 500),
                    page("/boom", "/boom", Map.of()),
                    focus("cause", "logs"),
                    null),
            new Scenario(
                    "partner-feed-import",
                    Theme.FAILURES,
                    "Partner feed import",
                    "Imports a feed that always fails twice and still answers 200. The Logs tab folds the two stack traces, one with a suppressed exception.",
                    List.of("Logs", "Stack traces"),
                    get("/orders/import"),
                    null,
                    focus("", "logs"),
                    null),
            new Scenario(
                    "unknown-product",
                    Theme.FAILURES,
                    "Order an unknown product",
                    "Orders a SKU that is not in the inventory and gets a 400. Peekaboot flags the request as a client error and fails nothing.",
                    List.of("Client error", "Request"),
                    post("/api/orders", ORDER_JSON.formatted("NO-SUCH-PRODUCT", 1), 400),
                    null,
                    focus("issue:CLIENT_ERROR", "request"),
                    null),
            new Scenario(
                    "out-of-stock",
                    Theme.FAILURES,
                    "Order more than in stock",
                    "Orders more units than the stock holds and gets a 409. Peekaboot flags the request as a client error and fails nothing.",
                    List.of("Client error", "Request"),
                    post("/api/orders", ORDER_JSON.formatted("GADGET-1", 100000), 409),
                    null,
                    focus("issue:CLIENT_ERROR", "request"),
                    null),
            new Scenario(
                    "goods-receipt",
                    Theme.FAILURES,
                    "Goods receipt that fails halfway",
                    "Raises the stock in one database, then writes the receipt to another, where a delivery note too long for its column fails. No transaction spans both, so the stock stays raised and every further try raises it again.",
                    List.of("Errors", "Two datasources", "Transactions"),
                    post(
                            "/goods-receipts?sku=WIDGET-1&quantity=24"
                                    + "&deliveryNote=Two+pallets+from+the+Tuesday+truck,+one+corner+damaged",
                            null,
                            500),
                    page("/goods-receipts", "/goods-receipts", Map.of()),
                    focus("cause", "spans"),
                    null),
            new Scenario(
                    "forward",
                    Theme.REQUESTS,
                    "Forward: a nested dispatch",
                    "Forwards to the person list, so the trace holds a nested dispatch. Look at how the spans of the second dispatch hang under the first.",
                    List.of("Spans", "Forward"),
                    get("/people"),
                    page("/people", "/people", Map.of()),
                    focus("", "spans"),
                    null),
            new Scenario(
                    "slow-report",
                    Theme.REQUESTS,
                    "A slow JSON report",
                    "Runs three artificially slow stages, each observed on its own. The span tree shows which stage took the time.",
                    List.of("Spans", "Slow bucket", "Hotspot"),
                    get("/api/orders/1/report"),
                    null,
                    focus("hotspot", "spans"),
                    null),
            new Scenario(
                    "json-vs-view",
                    Theme.REQUESTS,
                    "JSON beside a rendered view",
                    "The person list two ways: the page renders a view, Run on the hub fetches the same lookup as JSON. Only the page's span tree has a view-render span under the handler.",
                    List.of("Spans", "REST"),
                    get("/api/person/all"),
                    page("/persons", "/persons", Map.of()),
                    focus("", "spans"),
                    null),
            latest(
                    "order-reconciler",
                    Theme.BACKGROUND,
                    "Order reconciler",
                    "Logs a warning for every order still placed. The scheduler's observation is the root span, and the trace counts as a scheduled job.",
                    List.of("Scheduled job", "Logs"),
                    new LatestRun("SCHEDULED_JOB", "orderReconciler.reconcileOrders", "every 2 minutes"),
                    focus("", "logs")),
            latest(
                    "failing-job",
                    Theme.BACKGROUND,
                    "A failing scheduled job",
                    "Throws on every run. The trace lands in Errors with the exception as its cause.",
                    List.of("Scheduled job", "Errors"),
                    new LatestRun("SCHEDULED_JOB", "scheduler.fixedDelay", "every 5 minutes"),
                    focus("cause", "logs")),
            latest(
                    "job-logs-error",
                    Theme.BACKGROUND,
                    "A job that logs an error",
                    "Logs an ERROR without failing. The job's trace shows the log line on the Logs tab while the job itself succeeds.",
                    List.of("Scheduled job", "Logs"),
                    new LatestRun("SCHEDULED_JOB", "scheduler.fixedRate", "every hour"),
                    focus("", "logs")));

    private final List<Scenario> scenarios;

    /** Without messaging its endpoints do not exist, so its scenarios are left out rather than shown dead. */
    public ScenarioCatalogue(
            @Value("${app.messaging.enabled:false}") boolean messagingEnabled,
            @Value("${app.showcase.tracking:true}") boolean trackingListed) {

        this.scenarios = Stream.concat(
                        Stream.of(placeOrder(messagingEnabled)),
                        AFTER_PLACE_ORDER.stream()
                                .filter(scenario -> messagingEnabled || scenario.theme() != Theme.MESSAGING)
                                .filter(scenario -> trackingListed || !"tracking".equals(scenario.id())))
                .toList();
    }

    public List<Scenario> all() {
        return scenarios;
    }

    public Map<Theme, List<Scenario>> byTheme() {
        return scenarios.stream()
                .collect(Collectors.groupingBy(
                        Scenario::theme, () -> new EnumMap<>(Theme.class), Collectors.toUnmodifiableList()));
    }

    public Optional<Scenario> byId(String id) {
        return scenarios.stream().filter(scenario -> scenario.id().equals(id)).findFirst();
    }

    public Optional<Scenario> forPage(String path, Map<String, String[]> parameters) {
        PathContainer requestPath = PathContainer.parsePath(path);
        Scenario best = null;
        int bestSpecificity = -1;
        for (Scenario scenario : scenarios) {
            Page page = scenario.page();
            if (page != null && page.query().size() > bestSpecificity && matches(page, requestPath, parameters)) {
                best = scenario;
                bestSpecificity = page.query().size();
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean matches(Page page, PathContainer path, Map<String, String[]> parameters) {
        return PathPatternParser.defaultInstance.parse(page.route()).matches(path)
                && page.query().entrySet().stream()
                        .allMatch(entry -> hasValue(parameters.get(entry.getKey()), entry.getValue()));
    }

    private static boolean hasValue(String @Nullable [] values, String expected) {
        return values != null && List.of(values).contains(expected);
    }

    private static Scenario placeOrder(boolean messagingEnabled) {
        // Without messaging no consumer comes, and waiting for one would hold the card for the hub's whole poll.
        return messagingEnabled
                ? placeOrder(
                        "Writes an order in one transaction, fires three event listeners and publishes the order to Kafka. The link lands on the consumer that picks it up in the same trace and mails the confirmation.",
                        List.of("Spans", "Transactions", "Events", "Kafka", "Mail"),
                        "kind:CONSUMER|name:order.placed")
                : placeOrder(
                        "Writes an order in one transaction and fires three event listeners. The link lands on order.placed, the span of the listener the application observes itself.",
                        List.of("Spans", "Transactions", "Events"),
                        "name:order.placed");
    }

    private static Scenario placeOrder(String description, List<String> chips, String rules) {
        return new Scenario(
                "place-order",
                Theme.START,
                "Place an order",
                description,
                chips,
                post("/api/orders", ORDER_JSON.formatted("WIDGET-1", 1), 201),
                null,
                focus(rules, "spans"),
                null);
    }

    private static Scenario latest(
            String id,
            Theme theme,
            String title,
            String description,
            List<String> chips,
            LatestRun latestRun,
            Focus focus) {
        return new Scenario(id, theme, title, description, chips, null, null, focus, latestRun);
    }

    private static Run get(String path) {
        return get(path, 200);
    }

    private static Run get(String path, int expectedStatus) {
        return new Run("GET", path, null, expectedStatus, TraceSource.SERVER_TIMING);
    }

    private static Run post(String path, @Nullable String jsonBody, int expectedStatus) {
        return post(path, jsonBody, expectedStatus, TraceSource.SERVER_TIMING);
    }

    private static Run post(String path, @Nullable String jsonBody, int expectedStatus, TraceSource traceSource) {
        return new Run("POST", path, jsonBody, expectedStatus, traceSource);
    }

    private static Page page(String href, String route, Map<String, String> query) {
        return new Page(href, route, query);
    }

    private static Focus focus(String rules, String tab) {
        return new Focus(rules, tab);
    }
}
