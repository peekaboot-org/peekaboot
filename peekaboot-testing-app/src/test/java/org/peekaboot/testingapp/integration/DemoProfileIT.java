package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.ttddyy.dsproxy.listener.logging.SLF4JQueryLoggingListener;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.security.SecurityPostureListener;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.order.NewOrder;
import org.peekaboot.testsupport.LogCapture;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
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
    static final GenericContainer<?> HTTPBIN = new GenericContainer<>(TestImages.HTTPBIN)
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/status/200").forPort(8080));

    static {
        writeSecret("spring.datasource.password", POSTGRES.getPassword());
        writeSecret("app.datasource.inventory.password", MYSQL.getPassword());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcClient orders;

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

    @Test
    void redirectsKeepTheForwardedSchemeAndHost() {
        ResponseEntity<String> response = api.withHeader("X-Forwarded-Proto", "https")
                .withHeader("X-Forwarded-Host", "demo.peekaboot.org")
                .postForm("/inventory/restock", new LinkedMultiValueMap<>());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation()).isEqualTo(URI.create("https://demo.peekaboot.org/orders"));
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
        long lastSeededId = orders.sql("SELECT max(id) FROM customer_order")
                .query(Long.class)
                .single();
        try {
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
        } finally {
            orders.sql("DELETE FROM order_line WHERE order_id > ?")
                    .param(lastSeededId)
                    .update();
            orders.sql("DELETE FROM customer_order WHERE id > ?")
                    .param(lastSeededId)
                    .update();
        }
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
                "DEMO_HTTPBIN_ADDRESS", address(HTTPBIN, 8080));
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
        FutureTask<ConfigurableApplicationContext> launch = new FutureTask<>(() ->
                new SpringApplicationBuilder(TestingApp.class).profiles("demo").run(args));
        new Thread(launch, "deployment-launch").start();
        try {
            return launch.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the deployment launch started", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("the deployment launch failed", e.getCause());
        }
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
