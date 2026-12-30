package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.inventory.InventoryRepository;
import org.peekaboot.testingapp.inventory.Product;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import tools.jackson.databind.JsonNode;

/**
 * A repeated product lookup is served by Redis. Lettuce's detached upkeep commands are pinned as
 * maintenance, and the tag the Queries tab names a command by is pinned too. A Redis command is
 * listed there but not counted as a SQL query; the rest of the dashboard's handling of its spans
 * is logged, not pinned.
 */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.cache.type=redis", "management.health.redis.enabled=true"})
@ActiveProfiles("test")
class RedisTraceIT {

    private static final Logger log = LoggerFactory.getLogger(RedisTraceIT.class);

    private static final String EVERY_TYPE = "rootActionType=*";
    private static final String NO_TYPE_NAMED = "";

    @Container
    @ServiceConnection
    static final GenericContainer<?> REDIS = new GenericContainer<>(TestImages.REDIS).withExposedPorts(6379);

    @LocalServerPort
    private int port;

    @Autowired
    private InventoryRepository inventory;

    @Autowired
    @Qualifier("inventory")
    private JdbcClient inventoryJdbcClient;

    private TraceApiClient traces;

    @AfterAll
    static void stopReactorSchedulers() {
        ReactorSchedulers.shutDown();
    }

    @BeforeEach
    void connect() {
        traces = new TraceApiClient(port);
    }

    @Test
    void aRepeatedLookupIsServedFromRedisInsteadOfTheInventory() {
        OrderFixtures.placeOrder(traces.api(), "GADGET-2", 1);
        ResponseEntity<String> repeated = OrderFixtures.placeOrder(traces.api(), "GADGET-2", 1);

        JsonNode trace =
                traces.awaitTrace(TraceApiClient.traceIdOf(repeated.getHeaders()), TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(SpanTree.tagValues(trace, "db.system")).contains("redis");
        assertThat(TraceQueries.statementsOn(trace, "inventory-db"))
                .as("the reservation still runs on the inventory; only the product lookup is cached")
                .anyMatch(sql -> sql.toLowerCase(Locale.ROOT).startsWith("update stock"))
                .noneMatch(sql -> sql.toLowerCase(Locale.ROOT).contains("from product"));

        log.info(
                "Lettuce spans on a cached order: summary.counts.queries.count={}, queries={}, rootActionType={}",
                trace.path("summary")
                        .path("counts")
                        .path("queries")
                        .path("count")
                        .asInt(),
                trace.path("data").path("queries"),
                trace.path("summary").path("rootActionType").asString(""));
        assertThat(sqlQueryCount(trace))
                .as("Redis commands are listed but not counted as queries")
                .isEqualTo(sqlQueries(trace).size());
        assertThat(redisCommandCount(trace))
                .as("the Redis commands are counted apart")
                .isEqualTo(redisQueries(trace).size());
    }

    @Test
    void aCacheMissWritesTheProductInsideTheRequestTrace() {
        ResponseEntity<String> first = OrderFixtures.placeOrder(traces.api(), "WIDGET-3", 1);

        JsonNode trace =
                traces.awaitTrace(TraceApiClient.traceIdOf(first.getHeaders()), TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(SpanTree.names(trace))
                .as("the lookup's get and the write after the miss")
                .contains("get", "set");
        assertThat(SpanTree.tagValuesOfSpansNamed(trace, "get", "db.operation"))
                .as("what the Queries tab shows, as a command has no statement")
                .containsExactly("GET");
        assertThat(redisQueries(trace))
                .as("the Queries tab lists the Redis commands")
                .isNotEmpty()
                .allMatch(query -> query.path("statement").isNull());
        assertThat(sqlQueries(trace)).as("and the SQL beside them").isNotEmpty();
        assertThat(sqlQueryCount(trace))
                .as("the summary counts the SQL queries only, not the Redis commands listed beside them")
                .isPositive()
                .isEqualTo(sqlQueries(trace).size());
        assertThat(redisCommandCount(trace))
                .as("and the Redis commands are counted apart")
                .isPositive()
                .isEqualTo(redisQueries(trace).size());
    }

    @Test
    void theHealthReportNamesTheRedisServer() {
        JsonNode redis =
                traces.api().getJson("/peekaboot/api/health").path("components").path("redis");
        assertThat(redis.path("status").asString()).isEqualTo("UP");
        assertThat(redis.path("connection")
                        .path("hosts")
                        .get(0)
                        .path("hostname")
                        .asString())
                .isEqualTo(REDIS.getHost());
        assertThat(redis.path("connection").path("hosts").get(0).path("port").asInt())
                .isEqualTo(REDIS.getMappedPort(6379));
        assertThat(redis.path("connection").path("database").isInt()).isTrue();
        assertThat(redis.path("connection").path("database").asInt()).isZero();
    }

    /**
     * The dashboard reads the actuator's health in-process, and Boot's reactive Redis health
     * indicator sends INFO with no parent span, so it starts a one-span trace of its own. That
     * trace is MAINTENANCE: listed when a request names the type or asks for every type, kept
     * out of the default view.
     */
    @Test
    void aDashboardHealthPollLeavesItsRedisInfoOutOfTheDefaultView() {
        Set<String> infoTracesBeforePoll = traces.listedTraces(EVERY_TYPE).stream()
                .filter(listed -> isRedisRootOf(listed, "INFO"))
                .map(listed -> listed.path("summary").path("traceId").asString(""))
                .collect(Collectors.toSet());

        traces.api()
                .restClient()
                .get()
                .uri("/peekaboot/api/actuator/all/insights")
                .retrieve()
                .toBodilessEntity();

        JsonNode trace = traces.awaitTraceOfType(
                RootActionType.MAINTENANCE,
                listed -> isRedisRootOf(listed, "INFO")
                        && !infoTracesBeforePoll.contains(
                                listed.path("summary").path("traceId").asString("")),
                TraceApiClient::rootOperation);

        String traceId = trace.path("summary").path("traceId").asString("");
        assertThat(traces.listedTraceIds(EVERY_TYPE)).contains(traceId);
        assertThat(traces.listedTraces(NO_TYPE_NAMED)).noneMatch(listed -> isRedisRootOf(listed, "INFO"));
    }

    /** Lettuce's handshake on a new connection, HELLO and then CLIENT SETINFO, arrives without a parent too. */
    @Test
    void connectionSetupCommandsAreMaintenance() {
        // Opens the cache's connection if no earlier test in this class did.
        OrderFixtures.placeOrder(traces.api(), "GADGET-2", 1);

        traces.awaitTraceOfType(
                RootActionType.MAINTENANCE, listed -> isRedisRootOf(listed, "HELLO"), TraceApiClient::rootOperation);

        assertThat(traces.listedTraces(NO_TYPE_NAMED))
                .noneMatch(listed -> isRedisRootOf(listed, "HELLO") || isRedisRootOf(listed, "CLIENT"));
    }

    /** A cached miss would hide a product added within the TTL. */
    @Test
    void aLookupOfAnUnknownSkuIsNotCached() {
        assertThat(inventory.findProduct("LATE-1")).isEmpty();

        inventoryJdbcClient
                .sql("INSERT INTO product (sku, name, price) VALUES ('LATE-1', 'Late Arrival', 9.99)")
                .update();

        assertThat(inventory.findProduct("LATE-1")).map(Product::name).contains("Late Arrival");
    }

    private static boolean isRedisQuery(JsonNode query) {
        return "redis".equals(query.path("dbSystem").asString(""));
    }

    /** The calls the Queries tab lists that are not Redis commands. */
    private static List<JsonNode> sqlQueries(JsonNode trace) {
        return listedQueries(trace).filter(query -> !isRedisQuery(query)).toList();
    }

    private static List<JsonNode> redisQueries(JsonNode trace) {
        return listedQueries(trace).filter(RedisTraceIT::isRedisQuery).toList();
    }

    private static Stream<JsonNode> listedQueries(JsonNode trace) {
        return trace.path("data").path("queries").valueStream();
    }

    private static long sqlQueryCount(JsonNode trace) {
        return trace.path("summary")
                .path("counts")
                .path("queries")
                .path("count")
                .asLong();
    }

    private static long redisCommandCount(JsonNode trace) {
        return trace.path("summary")
                .path("counts")
                .path("queries")
                .path("commandCounts")
                .path("Redis")
                .asLong();
    }

    private static boolean isRedisRootOf(JsonNode listed, String command) {
        JsonNode tags = listed.path("data").path("rootSpan").path("tags");
        return "redis".equals(tags.path("db.system").asString(""))
                && command.equals(tags.path("db.operation").asString(""));
    }
}
