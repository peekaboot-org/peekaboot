package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.peekaboot.testingapp.integration.SqlStudioApi.newId;
import static org.peekaboot.testingapp.integration.SqlStudioApi.ok;
import static org.peekaboot.testingapp.integration.SqlStudioApi.problem;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.fixtures.RequestThreadObservations;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;

/** SQL Studio over real HTTP, on the testing app's own two data sources. */
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "peekaboot.sql-studio.timeout=2s")
class SqlStudioApiIT extends TestingAppITBase {

    private static final String ORDERS = "dataSource";
    private static final String INVENTORY = "inventoryDataSource";

    private static final List<String> READING = List.of("/data-sources", "/data-sources/match", "/csrf");
    private static final List<String> RUNNING = List.of("/run", "/count", "/explain", "/format", "/cancel");

    @Autowired
    private RequestThreadObservations observations;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    private SqlStudioApi studio;

    @BeforeEach
    void openStudio() {
        studio = new SqlStudioApi(api);
    }

    /** So a route added later is held to every refusal below. */
    @Test
    void theRoutesNamedHereAreAllThereAre() {
        assertThat(mappings.getHandlerMethods().keySet())
                .flatExtracting(RequestMappingInfo::getPatternValues)
                .filteredOn(path -> path.startsWith(ApiMappings.SQL_STUDIO_PREFIX))
                .containsExactlyInAnyOrderElementsOf(Stream.concat(READING.stream(), RUNNING.stream())
                        .map(route -> SqlStudioApi.PATH + route)
                        .toList());
    }

    @Test
    void theFeatureIsPublished() {
        assertThat(api.getJson("/peekaboot/api/features").path("sqlStudio").asBoolean())
                .isTrue();
    }

    @Test
    void bothDataSourcesAreListedAndReachableByBeanName() {
        JsonNode answer = ok(studio.get("/data-sources"));

        assertThat(answer.path("formatter").asBoolean()).isTrue();
        assertThat(answer.path("dataSources").valueStream())
                .extracting(source -> source.path("name").asString())
                .containsExactlyInAnyOrder(ORDERS, INVENTORY);
        assertThat(answer.path("dataSources").valueStream()).allSatisfy(source -> {
            assertThat(source.path("product").asString()).isEqualTo("H2");
            assertThat(source.path("explain").asString()).isEqualTo("RAW");
            assertThat(source.path("pool").path("max").asInt()).isPositive();
        });

        ok(studio.run(ORDERS, "select count(*) from person", false));
        ok(studio.run(INVENTORY, "select count(*) from stock", false));
        assertThat(problem(studio.run(ORDERS, "select count(*) from stock", false), 422)
                        .path("sqlState")
                        .asString())
                .isEqualTo("42S02");
    }

    /** The same match as the span's call target, which names the data source on a trace of this run. */
    @Test
    void aQueryOfThisRunMatchesTheDataSourceItsCallTargetNames() {
        String traceId = traces.getAndAwaitComplete("/persons");
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.COMPLETE);
        String spanId =
                trace.path("data").path("queries").path(0).path("spanId").asString();
        JsonNode span = SpanTree.spanWithId(trace, spanId);

        assertThat(span.path("call").path("dataSource").path("value").asString())
                .as("the call target")
                .isEqualTo(ORDERS);
        assertThat(ok(studio.get("/data-sources/match?trace=" + traceId + "&span=" + spanId)))
                .isEqualTo(PeekabootApi.readJson("{\"dataSource\": \"" + ORDERS + "\", \"earlierRun\": false}"));
    }

    @Test
    void everyRouteAnswers() {
        assertThat(ok(studio.get("/csrf")).path("token").isNull()).isTrue();
        assertThat(ok(studio.run(ORDERS, "update person set id = id", false))
                        .path("outcome")
                        .asString())
                .isEqualTo("ROLLED_BACK");
        assertThat(ok(studio.post("/count", Map.of("id", newId(), "dataSource", ORDERS, "sql", "select 1")))
                        .path("count")
                        .asInt())
                .isEqualTo(1);
        assertThat(ok(studio.post(
                                "/explain",
                                Map.of("id", newId(), "dataSource", ORDERS, "sql", "select 1", "timings", false)))
                        .path("raw")
                        .asString())
                .containsIgnoringCase("select");
        assertThat(ok(studio.post("/format", Map.of("sql", "select id from person where id = 1")))
                        .path("sql")
                        .asString())
                .contains("\n");
        assertThat(ok(studio.post("/cancel", Map.of("id", "nothing")))
                        .path("cancelled")
                        .asBoolean())
                .isFalse();
    }

    @Test
    void everyProblemHasItsStatus() {
        assertThat(problem(studio.run(ORDERS, "rollback", false), 422)
                        .path("sqlState")
                        .isNull())
                .isTrue();
        problem(studio.run("payments", "select 1", false), 404);
        assertThat(problem(studio.run(" ", ORDERS, "select 1", false), 400)
                        .path("parameter")
                        .asString())
                .isEqualTo("id");
        problem(studio.post("/run", "{"), 400);
        assertThat(problem(studio.run(ORDERS, "select sum(x) from system_range(1, 1000000000000)", false), 504)
                        .path("detail")
                        .asString())
                .contains("2 seconds");
        ResponseEntity<String> text = page().restClient()
                .post()
                .uri(SqlStudioApi.PATH + "/run")
                .contentType(MediaType.TEXT_PLAIN)
                .body("{}")
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, response) -> {})
                .toEntity(String.class);
        problem(text, 415);
    }

    @Test
    void aSecondStatementIsBusyAndTheFirstCanBeCancelled() throws Exception {
        String slow = "select sum(x) from system_range(1, 1000000000000)";
        CompletableFuture<ResponseEntity<String>> first =
                CompletableFuture.supplyAsync(() -> studio.run("first", INVENTORY, slow, false));

        // refused as busy only while the first one runs
        await().atMost(PeekabootApi.ASYNC_TIMEOUT)
                .until(() -> studio.run("second", INVENTORY, "select 1", false)
                                .getStatusCode()
                                .value()
                        == 409);
        assertThat(ok(studio.post("/cancel", Map.of("id", "first")))
                        .path("cancelled")
                        .asBoolean())
                .isTrue();

        assertThat(problem(first.get(10, TimeUnit.SECONDS), 409)
                        .path("cancelled")
                        .asBoolean())
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"cross-site", "same-site", "none"})
    void noRouteAnswersAnotherSite(String site) {
        PeekabootApi other = api.withHeader("X-Peekaboot-Sql-Studio", "1").withHeader("Sec-Fetch-Site", site);

        assertEveryRouteRefuses(other);
    }

    @Test
    void noRouteAnswersWithoutTheHeader() {
        assertEveryRouteRefuses(api.withHeader("Sec-Fetch-Site", "same-origin"));
    }

    /** As on plain HTTP to another host, where a browser leaves Sec-Fetch-Site out. */
    @Test
    void anOriginThatIsThisHostStandsInForTheBrowsersWord() {
        PeekabootApi withHeader = api.withHeader("X-Peekaboot-Sql-Studio", "1");
        Map<String, Object> body = Map.of("id", "nothing");
        String cancel = SqlStudioApi.PATH + "/cancel";

        ok(withHeader.withHeader("Origin", "http://localhost:" + port).postJson(cancel, body));
        problem(
                withHeader
                        .withHeader("Origin", "http://localhost:" + (port + 1))
                        .postJson(cancel, body),
                403);
        problem(withHeader.postJson(cancel, body), 403);
    }

    @Test
    void nothingRunsOnGet() {
        assertThat(RUNNING)
                .allSatisfy(route -> assertThat(
                                studio.get(route + "?id=a").getStatusCode().value())
                        .as(route)
                        .isEqualTo(405));
    }

    /** The control comes first: an application request's query is observed. */
    @Test
    void aRunLeavesNoTraceAndNoQuerySample() {
        api.get("/persons");
        assertThat(observations.startedServing("/persons"))
                .as("the application's own query is observed, or this test proves nothing")
                .contains("jdbc.query");
        String traceId = UUID.randomUUID().toString().replace("-", "");

        ok(studio.withHeader("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                .run(ORDERS, "select id from person", false));

        assertThat(observations.startedServing(SqlStudioApi.PATH)).isEmpty();
        traces.assertLeftNoTrace(SqlStudioApi.PATH + "/run", traceId);
    }

    private PeekabootApi page() {
        return api.withHeader("X-Peekaboot-Sql-Studio", "1").withHeader("Sec-Fetch-Site", "same-origin");
    }

    private static void assertEveryRouteRefuses(PeekabootApi client) {
        assertThat(RUNNING).allSatisfy(route -> assertRefused(client.postJson(SqlStudioApi.PATH + route, "{}")));
        assertThat(READING)
                .allSatisfy(route -> assertThat(
                                client.statusOf(SqlStudioApi.PATH + route).value())
                        .as(route)
                        .isEqualTo(403));
    }

    private static void assertRefused(ResponseEntity<String> answer) {
        assertThat(problem(answer, 403).path("reason").asString()).isEqualTo("own-page-only");
    }

    /** The routes do not exist, so not even a refusal tells that this application knows SQL Studio. */
    @Nested
    @SpringBootTest(
            classes = TestingApp.class,
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = "peekaboot.sql-studio.enabled=false")
    class SwitchedOff {

        @Test
        void noRouteExists(@LocalServerPort int offPort) {
            PeekabootApi off = new PeekabootApi(offPort);
            SqlStudioApi offStudio = new SqlStudioApi(off);

            assertThat(RUNNING)
                    .allSatisfy(route -> assertThat(offStudio
                                    .post(route, Map.of("id", "a"))
                                    .getStatusCode()
                                    .value())
                            .as(route)
                            .isEqualTo(404));
            assertThat(READING)
                    .allSatisfy(route -> assertThat(
                                    offStudio.get(route).getStatusCode().value())
                            .as(route)
                            .isEqualTo(404));
            assertThat(off.getJson("/peekaboot/api/features").path("sqlStudio").asBoolean())
                    .isFalse();
        }
    }
}
