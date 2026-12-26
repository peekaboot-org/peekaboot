package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.ttddyy.dsproxy.listener.logging.SLF4JQueryLoggingListener;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.security.SecurityPostureListener;
import org.peekaboot.fixtures.DigestFixtureController;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.demo.DemoDataReset;
import org.peekaboot.testingapp.order.NewOrder;
import org.peekaboot.testsupport.LogCapture;
import org.peekaboot.testsupport.ResultSets;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/**
 * The testing app the way the public demo runs it: the {@code demo} profile against real sidecars,
 * its passwords read from a secrets tree, its addresses from the environment, behind a proxy that
 * forwards the visitor's address and the public host.
 */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.config.import=" + DemoProfileIT.CONFIG_IMPORT,
            "logging.file.name=" + DemoProfileIT.LOG_FILE,
            // The container host sets both, as environment variables.
            "management.endpoint.health.probes.enabled=true",
            "management.endpoint.health.probes.add-additional-paths=true",
            "management.endpoint.health.group.readiness.show-components=always",
            // As in application-test.yml: a trace's spans reach the store within the tests' wait.
            "management.opentelemetry.tracing.export.schedule-delay=50ms"
        })
@ActiveProfiles("demo")
// Only to fail a request with a tag that reaches the digest and the logs.
@Import(DigestFixtureController.class)
class DemoProfileIT {

    // The exclusions only because Spring Security is on this module's test classpath; the demo jar has none.
    static final String CONFIG_IMPORT =
            "optional:configtree:target/demo-profile-it/secrets/,classpath:servlet-security-exclusions.yml";

    static final String LOG_FILE = "target/demo-profile-it/peekaboot-testing-app.log";

    private static final Path SECRETS = Path.of("target", "demo-profile-it", "secrets");

    /** The visitor's three forwarded addresses all start with it. */
    private static final String VISITOR_PREFIX = "203.0.113.7";

    private static final Pattern PEEKABOOT_URL = Pattern.compile("(?:src|href)=\"([^\"]*/peekaboot(?:/[^\"]*)?)\"");

    private static final Pattern TOOLBAR_DATA =
            Pattern.compile("<script id=\"peekaboot-toolbar-data\" type=\"application/json\">(.*?)</script>");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(TestImages.POSTGRES)
            .withDatabaseName("sample_app_db")
            .withUsername("sample_app_db_user")
            .withPassword(UUID.randomUUID().toString());

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(TestImages.MYSQL)
            .withDatabaseName("inventory")
            .withUsername("inventory")
            .withPassword(UUID.randomUUID().toString());

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(TestImages.REDIS).withExposedPorts(6379);

    @Container
    static final GenericContainer<?> HTTPBIN = ProfileServiceSidecar.httpbin();

    @Container
    static final KafkaContainer KAFKA = MessagingContainers.kafka();

    @Container
    static final GenericContainer<?> MAILPIT = MessagingContainers.mailpit();

    static {
        writeSecret("spring.datasource.password", POSTGRES.getPassword());
        writeSecret("app.datasource.inventory.password", MYSQL.getPassword());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcClient orders;

    @Autowired
    @Qualifier("inventory")
    private JdbcClient inventory;

    @Autowired
    private DemoDataReset reset;

    @Autowired
    private ConfigurableEnvironment environment;

    private PeekabootApi api;

    private TraceApiClient traces;

    @DynamicPropertySource
    static void sidecarAddresses(DynamicPropertyRegistry registry) {
        sidecarAddresses().forEach((variable, address) -> registry.add(variable, () -> address));
    }

    @AfterAll
    static void stopReactorSchedulers() {
        ReactorSchedulers.shutDown();
    }

    @BeforeEach
    void connect() {
        reset.reset();
        traces = new TraceApiClient(port);
        api = traces.api();
    }

    @Test
    void readinessCoversTheDatabasesAndRedis() {
        assertThat(api.statusOf("/readyz")).isEqualTo(HttpStatus.OK);

        JsonNode readiness = api.getJson("/actuator/health/readiness");

        assertThat(readiness.path("components").propertyNames())
                .containsExactlyInAnyOrder("db", "redis", "readinessState");
    }

    @Test
    void anOrderOnTheDemoIsMailedThroughItsSidecars() {
        ResponseEntity<String> placed = api.postJson("/api/orders", new NewOrder(1L, "WIDGET-1", 1));
        String subject = "Order "
                + PeekabootApi.readJson(placed.getBody()).path("reference").asString() + " confirmed";

        assertThat(Mailpit.messagesTo(MAILPIT, "customer-1@example.com", subject))
                .contains(subject);
    }

    /** The container host drains a deployment until this metric counts no request in flight. */
    @Test
    void theInFlightRequestCountIsReadable() {
        JsonNode active = api.getJson("/actuator/metrics/http.server.requests.active");

        assertThat(active.path("measurements").findValuesAsString("statistic")).contains("ACTIVE_TASKS");
    }

    /** A trace's Logs tab shows each statement between the request's own lines. */
    @Test
    void statementsReachTheTracesLogs() {
        Logger statements = (Logger) LoggerFactory.getLogger(SLF4JQueryLoggingListener.class);
        Level previous = statements.getLevel();
        // logback-spring.xml opens this logger; logback-test.xml, which replaces it here, leaves it at INFO
        statements.setLevel(Level.TRACE);
        try {
            String traceId = traces.get("/api/person/424242");
            traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

            assertThat(api.get("/peekaboot/api/logs?traceId=" + traceId)).contains("from person");
        } finally {
            statements.setLevel(previous);
        }
    }

    /**
     * The demo container is a deployment launch, where Peekaboot arms its guard unless told not to;
     * this class's own context is a test launch, which never arms it. The posture warning is
     * Peekaboot's word that it detected a deployment.
     */
    @Test
    void theDashboardAnswersAnonymouslyOnADeploymentLaunch() {
        try (LogCapture posture = LogCapture.attach(SecurityPostureListener.class);
                ConfigurableApplicationContext deployed = launchAsDeployment()) {
            PeekabootApi deployedApi = new PeekabootApi(
                    ((WebServerApplicationContext) deployed).getWebServer().getPort());

            assertThat(deployedApi.statusOf("/peekaboot/ui/dashboard/index.html"))
                    .isEqualTo(HttpStatus.OK);
            assertThat(deployedApi.statusOf("/peekaboot/api/features")).isEqualTo(HttpStatus.OK);
            assertThat(posture.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .startsWith("Peekaboot is enabled with peekaboot.security.enabled=false on a deployment.");
            });
        }
    }

    /** The demo's data is fake, so it keeps the bind values a deployment leaves out by default. */
    @Test
    void theDemoRecordsBindValuesOnADeploymentLaunch() {
        try (LogCapture posture = LogCapture.attach(SecurityPostureListener.class);
                ConfigurableApplicationContext deployed = launchAsDeployment()) {
            TraceApiClient deployedTraces = new TraceApiClient(
                    ((WebServerApplicationContext) deployed).getWebServer().getPort());
            String traceId = deployedTraces.get("/api/person/424242");
            JsonNode trace = deployedTraces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

            assertThat(TraceQueries.queryContaining(trace, "from person")
                            .path("statement")
                            .path("parameters")
                            .toString())
                    .isEqualTo("[[\"424242\"]]");
            assertThat(posture.events())
                    .singleElement()
                    .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
        }
    }

    @Test
    void pagesCarryTheToolbar() {
        String page = api.get("/persons");

        assertThat(page).contains("peekaboot-toolbar-data").contains("src=\"/peekaboot/ui/toolbar/toolbar.js\"");
    }

    @Test
    void askingToUnmaskStillGetsMaskedValues() {
        JsonNode config =
                api.getJson("/peekaboot/api/actuator/all/insights?unmask=true").path("config");

        JsonNode password = ActuatorInsightsJson.findConfigInfoProperty(config, "spring.datasource", "password");
        assertThat(password).as("spring.datasource.password in /configprops").isNotNull();
        assertThat(password.path("value").asString()).isEqualTo("******");
    }

    @Test
    void theDemoServesNoSqlStudio() {
        assertThat(api.getJson("/peekaboot/api/features").path("sqlStudio").asBoolean(true))
                .isFalse();
        assertThat(api.statusOf("/peekaboot/api/sql-studio/data-sources")).isEqualTo(HttpStatus.NOT_FOUND);
        // said in the profile itself, since a local run would switch it on
        assertThat(environment.getPropertySources())
                .filteredOn(source -> source.getName().contains("application-demo.yml"))
                .extracting(source -> source.getProperty("peekaboot.sql-studio.enabled"))
                .containsExactly(false);
    }

    @Test
    void theDemoHidesHostDetails() {
        JsonNode runtime = api.getJson("/peekaboot/api/actuator/all/insights").path("runtime");

        assertThat(runtime.path("hostDetailsHidden").asBoolean()).isTrue();
        assertThat(runtime.path("process").isNull()).isTrue();
    }

    /** The demo loads no parcels to search, so its hub does not offer the case. */
    @Test
    void theHubLeavesTheTrackingCaseOut() {
        assertThat(api.get("/")).contains("id=\"scenario-checkout\"").doesNotContain("id=\"scenario-tracking\"");
    }

    @Test
    void theTraceStoreKeepsTwoHundred() {
        String lastTraceId = null;
        for (int i = 0; i < 210; i++) {
            lastTraceId = traces.get("/persons");
        }
        // spans are exported in the order they ended, so every earlier request is stored once the last one's root is
        traces.awaitTrace(lastTraceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode listing = api.getJson("/peekaboot/api/traces");

        assertThat(listing.path("bucketCounts").path("all").asInt()).isEqualTo(200);
    }

    @Test
    void noTraceHoldsTheVisitorsAddress() {
        ResponseEntity<Void> response = api.restClient()
                .get()
                .uri("/persons")
                .header("X-Forwarded-For", VISITOR_PREFIX + "7")
                .header("X-Real-IP", VISITOR_PREFIX + "8")
                .header("CF-Connecting-IP", VISITOR_PREFIX + "9")
                .retrieve()
                .toBodilessEntity();
        String traceId = TraceApiClient.traceIdOf(response.getHeaders());
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(TraceApiClient.requestHeadersOf(trace))
                .containsEntry("x-real-ip", "******")
                .containsEntry("cf-connecting-ip", "******");
        assertThat(List.of(
                        api.get("/peekaboot/api/traces/" + traceId),
                        api.get("/peekaboot/api/traces?view=full"),
                        api.get("/peekaboot/api/logs?traceId=" + traceId)))
                .allSatisfy(json -> assertThat(json).doesNotContain(VISITOR_PREFIX));
    }

    /** Resolved the way a browser does, because Tomcat writes the Location absolute up to Boot 4.1 and relative from 4.2. */
    @Test
    void redirectsKeepTheForwardedSchemeAndHost() {
        URI requested = URI.create("https://demo.peekaboot.org/inventory/restock");
        ResponseEntity<String> response = api.withHeader("X-Forwarded-Proto", "https")
                .withHeader("X-Forwarded-Host", "demo.peekaboot.org")
                .postForm("/inventory/restock", new LinkedMultiValueMap<>());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(requested.resolve(response.getHeaders().getLocation()))
                .isEqualTo(URI.create(
                        "https://demo.peekaboot.org/orders?via=" + TraceApiClient.traceIdOf(response.getHeaders())));
    }

    /** With the framework strategy Spring would read the prefix into the page's base path and load the bar from it. */
    @Test
    void aForwardedPrefixCannotMoveTheToolbarScript() {
        String page = api.withHeader("X-Forwarded-Prefix", "//evil.example").get("/persons");

        List<String> peekabootUrls = PEEKABOOT_URL
                .matcher(page)
                .results()
                .map(match -> match.group(1))
                .toList();
        assertThat(peekabootUrls)
                .contains("/peekaboot/ui/toolbar/toolbar.js")
                .allSatisfy(url -> assertThat(url).matches("/peekaboot(/.*)?"));
        Matcher toolbarData = TOOLBAR_DATA.matcher(page);
        assertThat(toolbarData.find()).as("the toolbar data blob").isTrue();
        assertThat(PeekabootApi.readJson(toolbarData.group(1)).path("basePath").asString())
                .isEqualTo("/peekaboot");
        assertThat(page).doesNotContain("evil.example");
    }

    @Test
    void ordersStopAtTwoHundred() {
        long held = orders.sql("SELECT count(*) FROM customer_order")
                .query(Long.class)
                .single();
        orders.sql("""
                        INSERT INTO customer_order (reference, customer_id, status, placed_at)
                        SELECT 'DEMO-IT-' || n, 1, 'PLACED', now() FROM generate_series(1, ?) AS n
                        """).param(199 - held).update();

        ResponseEntity<String> lastPlaced = api.postJson("/api/orders", new NewOrder(1L, "WIDGET-1", 1));
        ResponseEntity<String> refused = api.postForm("/orders", orderForm());

        assertThat(lastPlaced.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(refused.getBody()).contains("resets them every hour");
        assertThat(api.postForm("/checkout", new LinkedMultiValueMap<>()).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void theResetRestoresTheSeededPersonsOrdersAndStock() {
        orders.sql("UPDATE person SET first_name = 'Renamed' WHERE id = 1").update();
        orders.sql(
                        "INSERT INTO customer_order (reference, customer_id, status, placed_at) VALUES ('DEMO-IT-EXTRA', 1, 'PLACED', now())")
                .update();
        ResponseEntity<String> placed = api.postJson("/api/orders", new NewOrder(1L, "WIDGET-1", 1));
        assertThat(placed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(stock()).containsEntry("WIDGET-1", 499);
        // paid through the sidecar the profile names, so the reset also meets a checkout's order
        assertThat(api.postJson("/api/checkout", Map.of()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        orders.sql("UPDATE cart_line SET quantity = 9").update();
        LinkedMultiValueMap<String, String> returned = new LinkedMultiValueMap<>();
        returned.add("order", "PK-1001");
        assertThat(api.postForm("/returns", returned).getStatusCode()).isEqualTo(HttpStatus.FOUND);
        // awaited, so the refund is not still on its way when the reset takes its rows away
        await().atMost(PeekabootApi.ASYNC_TIMEOUT)
                .until(() -> orders.sql("SELECT status FROM return_request")
                        .query(String.class)
                        .list()
                        .contains("REFUNDED"));
        LinkedMultiValueMap<String, String> received = new LinkedMultiValueMap<>();
        received.add("sku", "WIDGET-2");
        received.add("quantity", "24");
        assertThat(api.postForm("/goods-receipts", received).getStatusCode()).isEqualTo(HttpStatus.FOUND);

        reset.reset();

        assertThat(orders.sql("SELECT count(*) FROM goods_receipt")
                        .query(Long.class)
                        .single())
                .isZero();

        assertThat(orders.sql("SELECT count(*) FROM return_request")
                        .query(Long.class)
                        .single())
                .isZero();

        assertThat(orders.sql("SELECT id || ' ' || first_name || ' ' || last_name FROM person ORDER BY id")
                        .query(String.class)
                        .list())
                .containsExactly("1 John Doe", "2 Jane Smith", "3 Bob Johnson");
        assertThat(orders.sql("SELECT id || ' ' || reference FROM customer_order ORDER BY id")
                        .query(String.class)
                        .list())
                .containsExactly(
                        "1 PK-1001",
                        "2 PK-1002",
                        "3 PK-1003",
                        "4 PK-1004",
                        "5 PK-1005",
                        "6 PK-1006",
                        "7 PK-1007",
                        "8 PK-1008");
        assertThat(orders.sql("SELECT count(*) FROM order_line")
                        .query(Long.class)
                        .single())
                .isEqualTo(15);
        assertThat(orders.sql(
                                "SELECT id || ' ' || customer_id || ' ' || sku || ' ' || quantity FROM cart_line ORDER BY id")
                        .query(String.class)
                        .list())
                .containsExactly("1 1 WIDGET-1 2", "2 1 WIDGET-2 1");
        assertThat(orders.sql("SELECT reference FROM customer_order WHERE payment_reference IS NULL")
                        .query(String.class)
                        .list())
                .containsExactly("PK-1003");
        assertThat(stock())
                .containsOnly(
                        Map.entry("WIDGET-1", 500),
                        Map.entry("WIDGET-2", 500),
                        Map.entry("WIDGET-3", 500),
                        Map.entry("WIDGET-4", 500),
                        Map.entry("GADGET-1", 50),
                        Map.entry("GADGET-2", 50),
                        Map.entry("GADGET-3", 50));
    }

    @Test
    void theHourlyResetForgetsWhatVisitorsLeftInTraces() {
        String marker = "pk-visitor-" + UUID.randomUUID();
        String viewed = traces.get("/persons?visitor=" + marker);
        String failed = traces.get(DigestFixtureController.PATH + "?tag=" + marker);
        traces.awaitTrace(viewed, TraceApiClient.COMPLETE);
        traces.awaitTrace(failed, TraceApiClient.COMPLETE);
        assertThat(api.get("/peekaboot/api/traces?view=full")).contains(marker);
        assertThat(api.get("/peekaboot/api/logs?q=" + marker)).contains(marker);
        assertThat(api.get("/peekaboot/api/errors")).contains(marker);

        reset.reset();

        assertThat(traces.listedTraceIds("")).doesNotContain(viewed, failed);
        assertThat(api.get("/peekaboot/api/traces?view=full")).doesNotContain(marker);
        assertThat(api.get("/peekaboot/api/logs?q=" + marker)).doesNotContain(marker);
        assertThat(api.get("/peekaboot/api/errors")).doesNotContain(marker);
        String after = traces.get("/persons");
        traces.awaitTrace(after, TraceApiClient.COMPLETE);
        assertThat(traces.listedTraceIds("")).contains(after);
    }

    @Test
    void aResetThatFailsStillForgetsWhatVisitorsLeftInTraces() {
        String viewed = traces.get("/persons?visitor=pk-visitor-" + UUID.randomUUID());
        traces.awaitTrace(viewed, TraceApiClient.COMPLETE);
        assertThat(traces.listedTraceIds("")).contains(viewed);
        orders.sql("ALTER TABLE order_line RENAME TO order_line_hidden").update();

        try {
            assertThatThrownBy(reset::reset).isInstanceOf(DataAccessException.class);
        } finally {
            orders.sql("ALTER TABLE order_line_hidden RENAME TO order_line").update();
        }

        assertThat(traces.listedTraceIds("")).doesNotContain(viewed);
    }

    /** An order holds customer_order before it writes its line; the reset must queue behind it, not deadlock with it. */
    @Test
    void theResetWaitsForAnOrderInFlight() throws Exception {
        CompletableFuture<Void> resetting;
        try (Connection order = POSTGRES.createConnection("")) {
            order.setAutoCommit(false);
            long orderId;
            try (Statement statement = order.createStatement();
                    ResultSet inserted = statement.executeQuery(
                            "INSERT INTO customer_order (reference, customer_id, status, placed_at)"
                                    + " VALUES ('DEMO-IT-IN-FLIGHT', 1, 'PLACED', now()) RETURNING id")) {
                ResultSets.assertHasRow(inserted);
                orderId = inserted.getLong(1);
            }

            resetting = CompletableFuture.runAsync(reset::reset);
            await().atMost(PeekabootApi.ASYNC_TIMEOUT).until(() -> theResetWaitsFor("customer_order"));

            try (PreparedStatement line = order.prepareStatement(
                    "INSERT INTO order_line (order_id, sku, quantity, unit_price) VALUES (?, 'WIDGET-1', 1, 9.99)")) {
                line.setLong(1, orderId);
                line.executeUpdate();
            }
            order.commit();
        }

        resetting.get(PeekabootApi.ASYNC_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        assertThat(orders.sql("SELECT count(*) FROM customer_order")
                        .query(Long.class)
                        .single())
                .isEqualTo(8);
    }

    /** A checkout reads the cart before it writes its order; the reset must lock in that order too. */
    @Test
    void theResetWaitsForACheckoutInFlight() throws Exception {
        CompletableFuture<Void> resetting;
        try (Connection checkout = POSTGRES.createConnection("")) {
            checkout.setAutoCommit(false);
            try (Statement statement = checkout.createStatement()) {
                statement
                        .executeQuery("SELECT * FROM cart_line WHERE customer_id = 1")
                        .close();

                resetting = CompletableFuture.runAsync(reset::reset);
                await().atMost(PeekabootApi.ASYNC_TIMEOUT).until(() -> theResetWaitsFor("cart_line"));

                statement.executeUpdate("INSERT INTO customer_order (reference, customer_id, status, placed_at)"
                        + " VALUES ('DEMO-IT-CHECKOUT', 1, 'PLACED', now())");
            }
            checkout.commit();
        }

        resetting.get(PeekabootApi.ASYNC_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        assertThat(orders.sql("SELECT count(*) FROM customer_order")
                        .query(Long.class)
                        .single())
                .isEqualTo(8);
    }

    /** A return reads its order before it writes its row; the reset must lock in that order too. */
    @Test
    void theResetWaitsForAReturnInFlight() throws Exception {
        CompletableFuture<Void> resetting;
        try (Connection returning = POSTGRES.createConnection("")) {
            returning.setAutoCommit(false);
            try (Statement statement = returning.createStatement()) {
                statement
                        .executeQuery("SELECT * FROM customer_order WHERE reference = 'PK-1001'")
                        .close();

                resetting = CompletableFuture.runAsync(reset::reset);
                await().atMost(PeekabootApi.ASYNC_TIMEOUT).until(() -> theResetWaitsFor("customer_order"));

                statement.executeUpdate("INSERT INTO return_request (order_id, reason, status, requested_at)"
                        + " VALUES (1, '', 'REQUESTED', now())");
            }
            returning.commit();
        }

        resetting.get(PeekabootApi.ASYNC_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        assertThat(orders.sql("SELECT count(*) FROM return_request")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void theSequencesStartAfterTheSeedAgain() {
        orders.sql("INSERT INTO person (first_name, last_name) VALUES ('Extra', 'Person')")
                .update();

        reset.reset();

        assertThat(orders.sql("INSERT INTO person (first_name, last_name) VALUES ('Next', 'Person') RETURNING id")
                        .query(Long.class)
                        .single())
                .isEqualTo(4L);
    }

    @Test
    void theMigrationHistoriesStayUntouched() {
        long flyway = orders.sql("SELECT count(*) FROM flyway_schema_history")
                .query(Long.class)
                .single();
        long liquibase = inventory
                .sql("SELECT count(*) FROM DATABASECHANGELOG")
                .query(Long.class)
                .single();
        assertThat(flyway).as("the migrations Flyway ran").isPositive();
        assertThat(liquibase).as("the change sets Liquibase ran").isPositive();

        reset.reset();

        assertThat(orders.sql("SELECT count(*) FROM flyway_schema_history")
                        .query(Long.class)
                        .single())
                .isEqualTo(flyway);
        assertThat(inventory
                        .sql("SELECT count(*) FROM DATABASECHANGELOG")
                        .query(Long.class)
                        .single())
                .isEqualTo(liquibase);
    }

    @Test
    void eachResetLogsOneLine() {
        try (LogCapture logged = LogCapture.attach(DemoDataReset.class)) {
            reset.reset();

            assertThat(logged.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                assertThat(event.getFormattedMessage()).startsWith("Reset the demo data");
            });
        }
    }

    private boolean theResetWaitsFor(String table) {
        return orders.sql("SELECT count(*) FROM pg_locks WHERE NOT granted AND relation = ?::regclass")
                        .param(table)
                        .query(Long.class)
                        .single()
                > 0;
    }

    private Map<String, Integer> stock() {
        return inventory
                .sql("SELECT sku, quantity FROM stock")
                .query((rs, row) -> Map.entry(rs.getString("sku"), rs.getInt("quantity")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static MultiValueMap<String, String> orderForm() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("customerId", "1");
        form.add("sku", "WIDGET-1");
        form.add("quantity", "1");
        return form;
    }

    /** Each sidecar's {@code host:port}, under the variable the demo profile reads it from. */
    private static Map<String, String> sidecarAddresses() {
        return Map.of(
                "DEMO_POSTGRES_ADDRESS", address(POSTGRES, 5432),
                "DEMO_MYSQL_ADDRESS", address(MYSQL, 3306),
                "DEMO_REDIS_ADDRESS", address(REDIS, 6379),
                "DEMO_HTTPBIN_ADDRESS", address(HTTPBIN, 8080),
                "DEMO_KAFKA_ADDRESS", KAFKA.getBootstrapServers(),
                "DEMO_MAIL_ADDRESS", address(MAILPIT, MessagingContainers.SMTP_PORT));
    }

    /**
     * The app as the container starts it, as far as Peekaboot's launch detection can tell: no test
     * framework on the launching thread's stack, and a thread other than {@code main}.
     */
    private static ConfigurableApplicationContext launchAsDeployment() {
        String[] args = Stream.concat(
                        Stream.of(
                                "--server.port=0",
                                "--spring.config.import=" + CONFIG_IMPORT,
                                "--logging.file.name=" + LOG_FILE),
                        sidecarAddresses().entrySet().stream()
                                .map(sidecar -> "--" + sidecar.getKey() + "=" + sidecar.getValue()))
                .toArray(String[]::new);
        return DeploymentLaunch.start(new SpringApplicationBuilder(TestingApp.class).profiles("demo"), args);
    }

    private static String address(GenericContainer<?> container, int port) {
        return container.getHost() + ":" + container.getMappedPort(port);
    }

    private static void writeSecret(String property, String value) {
        try {
            Files.createDirectories(SECRETS);
            Files.writeString(SECRETS.resolve(property), value);
        } catch (IOException e) {
            throw new UncheckedIOException("could not write the secret " + property, e);
        }
    }
}
