package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.peekaboot.testingapp.entity.Person;
import org.peekaboot.testingapp.repository.PersonRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;

/**
 * The tags the spans of every outgoing call really carry, read from the stored spans (the API
 * serves the statement and its parameters apart from the tags). One MySQL inventory beside the H2
 * orders, Redis as the cache, Kafka and a go-httpbin profile service, so each shape comes from a
 * real client. The subclasses differ in the observation conventions the app runs under; the
 * JDBC mode (OpenTelemetry module or plain, {@code peekaboot.it.jdbc-mode}) is a property of the run.
 *
 * <p>Measured keys per shape, the record the classifier and the target code read. "Both" means
 * Micrometer's conventions and {@code management.observations.conventions=open-telemetry}, on Boot 4.1.2 and on
 * Boot 4.2.1 alike:
 *
 * <pre>
 * shape                         keys
 * outgoing HTTP (CLIENT, name   http.url (the full URL, query percent-encoded), method, uri (the template),
 *   "http get")                 client.name (the host), status, outcome, exception. Both. No url.full, url.path,
 *                               url.query, server.address, server.port, http.request.method: Spring Framework
 *                               7.1.1 ships no OpenTelemetry convention for the client, so the switch changes
 *                               only the server span.
 * server request (SERVER)       Micrometer: http.url (path only), method, uri (route), status, outcome, exception.
 *                               OpenTelemetry (Boot 4.2): http.request.method, url.path, url.scheme, http.route,
 *                               http.response.status_code, error.type, outcome. Boot 4.1 ignores the switch.
 * JDBC statement, OpenTelemetry  db.system.name, db.namespace (MySQL only), server.address and server.port (MySQL
 *   module (CLIENT, name         only; H2 has server.port=-1 and no address), db.operation.name,
 *   "SELECT stock")            db.collection.name, db.query.summary, db.query.text, jdbc.datasource.pool,
 *                               peer.service (MySQL: the database name; H2: the DataSource's generated name),
 *                               peekaboot.db.product (added by Peekaboot), peekaboot.query.parameters. No
 *                               jdbc.datasource.name.
 * JDBC statement, plain mode     jdbc.query[0], jdbc.datasource.name, jdbc.datasource.pool, jdbc.row-affected (writes),
 *   (CLIENT, name "query")       peekaboot.db.product, peer.service, peekaboot.query.parameters. No db.*, no
 *                               server.*: the span names neither host nor database.
 * JDBC connection, result-set   jdbc.datasource.driver (connection only), jdbc.datasource.name (MySQL: the database
 *   (CLIENT)                    name; H2: a generated name), jdbc.datasource.pool, jdbc.row-count (result-set),
 *                               peer.service (result-set). No db.*, server.*, net.*.
 * Redis command (CLIENT, name   db.system=redis, db.operation, net.sock.peer.addr, net.sock.peer.port,
 *   "get")                      net.transport, peer.service=Redis. Both. No server.address, no db.namespace, no
 *                               database index.
 * Kafka producer (PRODUCER)     messaging.system, messaging.operation=publish, messaging.destination.name,
 *                               messaging.destination.kind, peer.service ("Apache Kafka: " and the cluster id,
 *                               such as 4L6g3nShT-eMCtK--X86sw), spring.kafka.template.name. Both.
 * Kafka consumer (CONSUMER)     messaging.system, messaging.operation=process, messaging.source.name,
 *                               messaging.source.kind, messaging.kafka.*, messaging.consumer.id, peer.service,
 *                               spring.kafka.listener.id. Both.
 * </pre>
 *
 * <p>By key family, the names later code reads ({@code -} means the shape carries none):
 *
 * <pre>
 * HTTP full URL               http.url (client). Both.
 * HTTP method                 method (client). Server: method, or http.request.method under OpenTelemetry.
 * HTTP path                   - on the client: only the full URL has it. Server: http.url or url.path.
 * DB host / DB port           server.address / server.port (OpenTelemetry JDBC module only; plain mode has neither)
 * DB namespace                db.namespace (OpenTelemetry JDBC module), jdbc.datasource.name (MySQL: a plain-mode
 *                             statement, connection and result-set spans in any mode)
 * DB system                   db.system.name (OpenTelemetry JDBC module), peekaboot.db.product (any mode)
 * Redis host / Redis port     net.sock.peer.addr / net.sock.peer.port
 * Redis db                    -
 * messaging destination       messaging.destination.name (producer)
 * messaging source            messaging.source.name (consumer)
 * </pre>
 */
abstract class CallSpansContract extends TestingAppITBase implements MessagingSidecars, ProfileServiceSidecar {

    static final String MESSAGING_ON = "app.messaging.enabled=true";

    static final String CACHE_ON = "spring.cache.type=redis";

    private static final boolean PLAIN = "plain".equals(System.getProperty("peekaboot.it.jdbc-mode"));

    private static final String MYSQL_POOL = "inventory-db";

    private static final String H2_POOL = "orders-db";

    // No @ServiceConnection: that would hand MySQL to the primary DataSource's connection details.
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(TestImages.MYSQL);

    @Container
    @ServiceConnection
    static final GenericContainer<?> REDIS = new GenericContainer<>(TestImages.REDIS).withExposedPorts(6379);

    @DynamicPropertySource
    static void inventoryOnMySql(DynamicPropertyRegistry registry) {
        registry.add("app.datasource.inventory.url", MYSQL::getJdbcUrl);
        registry.add("app.datasource.inventory.username", MYSQL::getUsername);
        registry.add("app.datasource.inventory.password", MYSQL::getPassword);
    }

    /** Beside the profile service's key, so an order's charge and the cart's shipping rate call real keyed services. */
    @DynamicPropertySource
    static void paymentAndShippingOnHttpbin(DynamicPropertyRegistry registry) {
        registry.add("app.payment-service.url", () -> ProfileServiceSidecar.httpbinUrl() + "/delay/0.8");
        registry.add("app.shipping-service.url", () -> ProfileServiceSidecar.httpbinUrl() + "/status/503");
    }

    @Autowired
    private PersonRepository personRepository;

    @Autowired
    private TraceStore traceStore;

    /** Fails unless the run's observation conventions are the ones its class is named for. */
    protected abstract void assertConventionIsActive();

    /** Whether the server span takes the OpenTelemetry names, which Boot 4.2 gives it under that convention. */
    protected abstract boolean serverSpanHasOpenTelemetryNames();

    @BeforeEach
    void conventionIsTheOneUnderTest() {
        assertConventionIsActive();
    }

    /**
     * Places two orders, the second to find the product in Redis: SQL on both data sources, the
     * Kafka producer and the listener's consumer span in one trace.
     */
    private String orderTraceId() {
        OrderFixtures.placeOrder(api, "GADGET-2", 1);
        ResponseEntity<String> placed = OrderFixtures.placeOrder(api, "GADGET-2", 1);
        String traceId = TraceApiClient.traceIdOf(placed.getHeaders());
        traces.awaitTrace(traceId, CallSpansContract::hasConsumerSpan);
        return traceId;
    }

    private List<SpanData> orderSpans() {
        return storedSpans(orderTraceId());
    }

    private JsonNode servedOrderTrace() {
        return traces.awaitTrace(orderTraceId(), CallSpansContract::hasConsumerSpan);
    }

    /** The consumer span ends after the mail span inside it, so a wait for the mail alone races it. */
    private static boolean hasConsumerSpan(JsonNode trace) {
        return !SpanTree.spansOfKind(trace, "CONSUMER").isEmpty();
    }

    private String personPageTraceId(Person person) {
        ResponseEntity<String> page = api.restClient()
                .get()
                .uri("/persons/" + person.getId())
                .accept(MediaType.TEXT_HTML)
                .retrieve()
                .toEntity(String.class);
        String traceId = TraceApiClient.traceIdOf(page.getHeaders());
        traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);
        return traceId;
    }

    private List<SpanData> personPageSpans(Person person) {
        return storedSpans(personPageTraceId(person));
    }

    @Test
    void outgoingHttpSpanCarriesItsFullUrl() {
        Person person = savePerson();
        Map<String, String> tags =
                tagsOf(personPageSpans(person), "CLIENT", span -> span.tags().containsKey("http.url"));

        assertThat(tags)
                .containsEntry(
                        "http.url",
                        ProfileServiceSidecar.httpbinUrl() + "/anything/profiles/" + person.getId()
                                + "?email=grace%40example.com")
                .containsEntry("method", "GET")
                .containsEntry("uri", "/anything/profiles/{id}?email={email}")
                .containsEntry("client.name", "localhost")
                .containsEntry("status", "200")
                .containsKeys("outcome", "exception")
                .doesNotContainKeys(
                        "url.full",
                        "url.path",
                        "url.query",
                        "server.address",
                        "server.port",
                        "http.request.method",
                        "http.response.status_code");
    }

    @Test
    void serverRequestCarriesItsPathAndRoute() {
        JsonNode tags = traces.awaitTrace(traces.get("/persons"), TraceApiClient.ROOT_SPAN_EXPORTED)
                .path("data")
                .path("rootSpan")
                .path("tags");

        if (serverSpanHasOpenTelemetryNames()) {
            assertThat(tags.path("url.path").asString()).as("tags %s", tags).isEqualTo("/persons");
            assertThat(tags.path("url.scheme").asString()).as("tags %s", tags).isEqualTo("http");
            assertThat(tags.path("http.route").asString()).as("tags %s", tags).isEqualTo("/persons");
        } else {
            assertThat(tags.path("http.url").asString()).as("tags %s", tags).isEqualTo("/persons");
            assertThat(tags.path("uri").asString()).as("tags %s", tags).isEqualTo("/persons");
        }
    }

    @Test
    void jdbcStatementOnMySqlCarriesHostPortAndDatabase() {
        Map<String, String> tags = tagsOf(orderSpans(), "CLIENT", statementOn(MYSQL_POOL));

        assertThat(tags)
                .containsEntry("jdbc.datasource.pool", MYSQL_POOL)
                .containsEntry("peekaboot.db.product", "MYSQL")
                .containsEntry("peer.service", "test");
        if (PLAIN) {
            assertThat(tags)
                    .containsEntry("jdbc.datasource.name", "test")
                    .containsKey("jdbc.query[0]")
                    .doesNotContainKeys("db.system.name", "db.namespace", "server.address", "server.port");
        } else {
            assertThat(tags)
                    .containsEntry("db.system.name", "mysql")
                    .containsEntry("db.namespace", "test")
                    .doesNotContainKey("jdbc.datasource.name")
                    .containsEntry("server.address", MYSQL.getHost())
                    .containsEntry("server.port", String.valueOf(MYSQL.getMappedPort(3306)))
                    .containsKeys("db.query.text", "db.operation.name", "db.collection.name", "db.query.summary");
        }
    }

    @Test
    void jdbcStatementOnH2CarriesNoHost() {
        Map<String, String> tags = tagsOf(orderSpans(), "CLIENT", statementOn(H2_POOL));

        assertThat(tags)
                .containsEntry("jdbc.datasource.pool", H2_POOL)
                .containsEntry("peekaboot.db.product", "H2")
                .containsKey("peer.service")
                .doesNotContainKeys("server.address", "db.namespace");
        if (PLAIN) {
            assertThat(tags)
                    .containsKeys("jdbc.datasource.name", "jdbc.query[0]")
                    .doesNotContainKeys("db.system.name", "server.port");
        } else {
            assertThat(tags)
                    .containsEntry("db.system.name", "other_sql")
                    .containsEntry("server.port", "-1")
                    .containsKey("db.query.text");
        }
    }

    @Test
    void jdbcConnectionAndResultSetCarryOnlyDataSourceTags() {
        List<SpanData> spans = orderSpans();
        for (String pool : List.of(MYSQL_POOL, H2_POOL)) {
            for (String name : List.of("connection", "result-set")) {
                Map<String, String> tags = tagsOf(spans, "CLIENT", named(name, pool));

                assertThat(tags.keySet())
                        .as("%s span of %s", name, pool)
                        .contains("jdbc.datasource.name", "jdbc.datasource.pool")
                        .noneMatch(key -> key.startsWith("db.") || key.startsWith("server.") || key.startsWith("net."));
            }
        }
    }

    @Test
    void redisCommandCarriesItsPeer() {
        Map<String, String> tags = tagsOf(orderSpans(), "CLIENT", tagged("db.system", "redis"));

        assertThat(tags)
                .containsEntry("db.operation", "GET")
                .containsEntry("net.sock.peer.addr", REDIS.getHost())
                .containsEntry("net.sock.peer.port", String.valueOf(REDIS.getMappedPort(6379)))
                .containsEntry("net.transport", "IP.TCP")
                .containsEntry("peer.service", "Redis")
                .doesNotContainKeys("server.address", "server.port", "db.namespace", "db.system.name");
    }

    @Test
    void kafkaProducerAndConsumerCarryTheirDestination() {
        List<SpanData> spans = orderSpans();
        assertThat(tagsOf(spans, "PRODUCER", span -> true))
                .containsEntry("messaging.system", "kafka")
                .containsEntry("messaging.operation", "publish")
                .containsEntry("messaging.destination.name", "orders.placed")
                .containsEntry("messaging.destination.kind", "topic")
                .hasEntrySatisfying(
                        "peer.service", service -> assertThat(service).startsWith("Apache Kafka: "))
                .doesNotContainKeys("messaging.source.name", "server.address");
        assertThat(tagsOf(spans, "CONSUMER", span -> true))
                .containsEntry("messaging.system", "kafka")
                .containsEntry("messaging.operation", "process")
                .containsEntry("messaging.source.name", "orders.placed")
                .containsEntry("messaging.source.kind", "topic")
                .doesNotContainKeys("messaging.destination.name", "server.address");
    }

    @Test
    void outgoingHttpSpanIsOutgoing() {
        JsonNode trace = traces.awaitTrace(personPageTraceId(savePerson()), TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(callTypesOf(SpanTree.spansNamed(trace, "http get"))).containsOnly("OUTGOING");
    }

    @Test
    void jdbcStatementConnectionAndResultSetAreSql() {
        JsonNode trace = servedOrderTrace();

        for (String name : List.of("connection", "result-set")) {
            assertThat(callTypesOf(SpanTree.spansNamed(trace, name)))
                    .as("%s spans", name)
                    .isNotEmpty()
                    .containsOnly("SQL");
        }
        assertThat(callTypesOf(spansWithStatement(trace))).isNotEmpty().containsOnly("SQL");
    }

    @Test
    void redisCommandIsADataStoreCall() {
        JsonNode trace = servedOrderTrace();

        assertThat(callTypesOf(spansOfDbSystem(trace, "redis"))).isNotEmpty().containsOnly("DATA_STORE");
    }

    @Test
    void kafkaProducerAndConsumerAreMessaging() {
        JsonNode trace = servedOrderTrace();

        assertThat(callTypesOf(SpanTree.spansOfKind(trace, "PRODUCER")))
                .isNotEmpty()
                .containsOnly("MESSAGING");
        assertThat(callTypesOf(SpanTree.spansOfKind(trace, "CONSUMER")))
                .isNotEmpty()
                .containsOnly("MESSAGING");
    }

    @Test
    void theHandlerIsAppCodeAndTheRequestIsIncoming() {
        JsonNode trace = traces.awaitTrace(personPageTraceId(savePerson()), TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(trace.path("data").path("rootSpan").path("callType").asString())
                .isEqualTo("INCOMING");
        assertThat(SpanTree.spanTagged(trace, "handler.name", "PersonController.person")
                        .path("callType")
                        .asString())
                .isEqualTo("APP_CODE");
    }

    @Test
    void outgoingHttpTargetNamesTheProfileService() {
        Person person = savePerson();
        JsonNode trace = traces.awaitTrace(personPageTraceId(person), TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode call = SpanTree.spansNamed(trace, "http get").getFirst().path("call");

        assertFromSpan(call.path("method"), "GET");
        assertFromSpan(call.path("baseUrl"), ProfileServiceSidecar.httpbinUrl());
        assertFromSpan(call.path("path"), "/anything/profiles/" + person.getId());
        assertThat(call.at("/query/origin").asString()).isEqualTo("SPAN");
        assertThat(call.at("/query/value/0/name").asString()).isEqualTo("email");
        assertThat(call.at("/query/value/0/value").asString()).isEqualTo("grace@example.com");
    }

    @Test
    void outgoingHttpTargetMasksASecretInTheQuery() {
        String token = "ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8";
        Person person = savePerson(token + "@example.com");
        JsonNode trace = traces.awaitTrace(personPageTraceId(person), TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode call = SpanTree.spansNamed(trace, "http get").getFirst().path("call");

        assertThat(call.at("/query/value/0/name").asString()).isEqualTo("email");
        assertThat(call.at("/query/value/0/value").asString()).isEqualTo(MaskingEngine.MASK_LITERAL + "@example.com");
        assertThat(call.toString()).doesNotContain(token);
    }

    @Test
    void mySqlStatementTargetCarriesHostAndPortFromTheSpanAndTheDataSourceFromConfiguration() {
        JsonNode call = statementCallOn(servedOrderTrace(), MYSQL_POOL);

        String host = MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306);
        assertFromSpan(call.path("system"), "MySQL");
        if (PLAIN) {
            assertFromConfiguration(call.path("hosts"), List.of(host));
            assertFromConfiguration(call.path("database"), "test");
        } else {
            assertFromSpan(call.path("hosts"), List.of(host));
            assertFromSpan(call.path("database"), "test");
        }
        assertFromConfiguration(call.path("dataSource"), "inventoryDataSource");
    }

    /** The OpenTelemetry module calls H2 {@code other_sql}; Peekaboot's own product tag names it in every mode. */
    @Test
    void h2StatementTargetNamesH2() {
        assertFromSpan(statementCallOn(servedOrderTrace(), H2_POOL).path("system"), "H2");
    }

    @Test
    void h2ConnectionSpanTargetComesFromConfiguration() {
        JsonNode connection = SpanTree.spansNamed(servedOrderTrace(), "connection").stream()
                .filter(span ->
                        H2_POOL.equals(span.at("/tags/jdbc.datasource.pool").asString()))
                .findFirst()
                .orElseThrow();
        JsonNode call = connection.path("call");

        assertFromConfiguration(call.path("system"), "H2");
        assertThat(call.path("hosts").isNull())
                .as("an in-memory H2 has no host")
                .isTrue();
        assertThat(call.at("/database/origin").asString()).isEqualTo("CONFIGURATION");
        assertFromConfiguration(call.path("dataSource"), "dataSource");
    }

    @Test
    void redisTargetHasHostFromTheSpanAndIndexFromConfiguration() {
        JsonNode call = spansOfDbSystem(servedOrderTrace(), "redis").getFirst().path("call");

        assertFromSpan(call.path("system"), "Redis");
        assertFromSpan(call.path("hosts"), List.of(REDIS.getHost() + ":" + REDIS.getMappedPort(6379)));
        assertThat(call.at("/database/origin").asString()).isEqualTo("CONFIGURATION");
        assertThat(call.at("/database/value").asInt(-1)).isZero();
    }

    @Test
    void kafkaProducerAndConsumerTargetsNameTheTopic() {
        JsonNode trace = servedOrderTrace();

        JsonNode producer = SpanTree.spansOfKind(trace, "PRODUCER").getFirst().path("call");
        JsonNode consumer = SpanTree.spansOfKind(trace, "CONSUMER").getFirst().path("call");

        assertFromSpan(producer.path("destination"), "orders.placed");
        assertFromSpan(producer.path("direction"), "SEND");
        assertFromSpan(consumer.path("destination"), "orders.placed");
        assertFromSpan(consumer.path("direction"), "RECEIVE");
    }

    @Test
    void everyCallSpanTargetsItsSystem() {
        JsonNode trace = servedOrderTrace();

        assertThat(targetsOf(statementsOn(trace, H2_POOL))).isNotEmpty().containsOnly(H2_POOL);
        assertThat(targetsOf(statementsOn(trace, MYSQL_POOL))).isNotEmpty().containsOnly(MYSQL_POOL);
        assertThat(targetsOf(connectionsOn(trace, H2_POOL))).isNotEmpty().containsOnly(H2_POOL);
        assertThat(targetsOf(connectionsOn(trace, MYSQL_POOL))).isNotEmpty().containsOnly(MYSQL_POOL);
        assertThat(targetsOf(spansOfDbSystem(trace, "redis"))).isNotEmpty().containsOnly("Redis");
        assertThat(targetsOf(SpanTree.spansOfKind(trace, "PRODUCER")))
                .isNotEmpty()
                .containsOnly("Kafka");
    }

    @Test
    void anOutgoingCallTargetsItsServiceByTheNameOfItsKey() {
        JsonNode profile = traces.awaitTrace(personPageTraceId(savePerson()), TraceApiClient.ROOT_SPAN_EXPORTED);
        ResponseEntity<String> paid = api.postJson("/api/checkout", Map.of());
        JsonNode checkout =
                traces.awaitTrace(TraceApiClient.traceIdOf(paid.getHeaders()), TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(targetsOf(SpanTree.spansNamed(profile, "http get")))
                .isNotEmpty()
                .containsOnly("profile-service");
        assertThat(targetsOf(SpanTree.spansNamed(checkout, "http post")))
                .isNotEmpty()
                .containsOnly("payment-service");
    }

    private static List<String> targetsOf(List<JsonNode> spans) {
        return spans.stream()
                .map(span -> span.path("target").asString("<null>"))
                .toList();
    }

    private static List<JsonNode> statementsOn(JsonNode trace, String pool) {
        return spansWithStatement(trace).stream()
                .filter(span ->
                        pool.equals(span.at("/tags/jdbc.datasource.pool").asString()))
                .toList();
    }

    private static List<JsonNode> connectionsOn(JsonNode trace, String pool) {
        return SpanTree.spansNamed(trace, "connection").stream()
                .filter(span ->
                        pool.equals(span.at("/tags/jdbc.datasource.pool").asString()))
                .toList();
    }

    private static JsonNode statementCallOn(JsonNode trace, String pool) {
        return spansWithStatement(trace).stream()
                .filter(span ->
                        pool.equals(span.at("/tags/jdbc.datasource.pool").asString()))
                .findFirst()
                .orElseThrow()
                .path("call");
    }

    private static void assertFromSpan(JsonNode attributed, Object expected) {
        assertAttributed(attributed, expected, "SPAN");
    }

    private static void assertFromConfiguration(JsonNode attributed, Object expected) {
        assertAttributed(attributed, expected, "CONFIGURATION");
    }

    private static void assertAttributed(JsonNode attributed, Object expected, String origin) {
        assertThat(attributed.path("origin").asString()).isEqualTo(origin);
        JsonNode value = attributed.path("value");
        if (expected instanceof List<?> list) {
            assertThat(value.valueStream().map(JsonNode::asString))
                    .containsExactlyElementsOf(
                            list.stream().map(String::valueOf).toList());
        } else {
            assertThat(value.asString()).isEqualTo(expected);
        }
    }

    private static List<String> callTypesOf(List<JsonNode> spans) {
        return spans.stream().map(span -> span.path("callType").asString("")).toList();
    }

    /** The API serves a statement's text apart from its tags, so a statement span is the one with a {@code statement}. */
    private static List<JsonNode> spansWithStatement(JsonNode trace) {
        List<JsonNode> found = new ArrayList<>();
        collectWithStatement(trace.path("data").path("rootSpan"), found);
        return found;
    }

    private static void collectWithStatement(JsonNode span, List<JsonNode> found) {
        if (span.path("statement").isObject()) {
            found.add(span);
        }
        span.path("children").forEach(child -> collectWithStatement(child, found));
    }

    /** Every span of the served trace that records {@code system} as its database system, in walk order. */
    private static List<JsonNode> spansOfDbSystem(JsonNode trace, String system) {
        List<JsonNode> found = new ArrayList<>();
        collectOfDbSystem(trace.path("data").path("rootSpan"), system, found);
        return found;
    }

    private static void collectOfDbSystem(JsonNode span, String system, List<JsonNode> found) {
        JsonNode tags = span.path("tags");
        if (system.equals(tags.path("db.system").asString())
                || system.equals(tags.path("db.system.name").asString())) {
            found.add(span);
        }
        span.path("children").forEach(child -> collectOfDbSystem(child, system, found));
    }

    private Person savePerson() {
        return savePerson("grace@example.com");
    }

    private Person savePerson(String email) {
        Person person = new Person();
        person.setFirstName("Grace");
        person.setLastName("Hopper");
        person.setEmail(email);
        return personRepository.save(person);
    }

    private List<SpanData> storedSpans(String traceId) {
        return traceStore.getTrace(traceId).orElseThrow().snapshot().spans();
    }

    private static Predicate<SpanData> statementOn(String pool) {
        return span -> pool.equals(span.tags().get("jdbc.datasource.pool"))
                && (span.tags().containsKey("db.query.text") || span.tags().containsKey("jdbc.query[0]"));
    }

    private static Predicate<SpanData> tagged(String key, String value) {
        return span -> value.equals(span.tags().get(key));
    }

    private static Predicate<SpanData> named(String name, String pool) {
        return span -> name.equals(span.name()) && pool.equals(span.tags().get("jdbc.datasource.pool"));
    }

    /** The tags of the first span of {@code kind} that fits {@code shape}, so a test names the shape it pins. */
    private static Map<String, String> tagsOf(List<SpanData> spans, String kind, Predicate<SpanData> shape) {
        return spans.stream()
                .filter(span -> span.kind() != null && kind.equals(span.kind().name()))
                .filter(shape)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + kind + " span of the shape among " + spans))
                .tags();
    }
}
