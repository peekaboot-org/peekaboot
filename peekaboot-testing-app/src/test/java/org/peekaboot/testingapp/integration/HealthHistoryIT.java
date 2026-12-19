package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import tools.jackson.databind.JsonNode;

/**
 * The history of the calls to the health report, over real HTTP. The context is this class's own, so
 * every call it lists is one of this class's; each test still counts from the newest call before it.
 * The second property is read by nothing: {@code InsightsDisabledIT} sets the first alone, and this
 * keeps the two contexts apart.
 */
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"peekaboot.insights.enabled=false", "isolated-health-history=HealthHistoryIT"})
class HealthHistoryIT extends TestingAppITBase {

    private static final String HEALTH = "/peekaboot/api/health";

    private static final String HISTORY = "/peekaboot/api/health/history";

    private static final String CALL = "/peekaboot/api/health/history/{id}";

    private ApiContract contract;

    @BeforeEach
    void readTheDocument() {
        contract = ApiContract.servedBy(api);
    }

    @Test
    void aCallIsListedNewestFirstWithItsStatusCodeAndChecks() {
        long before = newestId();
        ApiContract.Exchange first = contract.fetch(HEALTH);
        ApiContract.Exchange second = contract.fetch(HEALTH);

        ApiContract.Exchange listed = contract.fetch(HISTORY);

        assertThat(listed.status()).isEqualTo(200);
        contract.assertMatches(HISTORY, listed);
        List<JsonNode> rows = rowsAfter(listed.json(), before);
        assertThat(rows).extracting(row -> row.path("id").asLong()).containsExactly(before + 2, before + 1);
        assertThat(rows.get(0).path("status").asString())
                .isEqualTo(second.json().path("status").asString());
        assertThat(rows.get(0).path("httpStatus").asInt()).isEqualTo(second.status());
        assertThat(rows.get(1).path("status").asString())
                .isEqualTo(first.json().path("status").asString());
        assertThat(rows.get(1).path("httpStatus").asInt()).isEqualTo(first.status());
        assertThat(rows.get(0).path("checks").valueStream())
                .filteredOn(check -> "ping".equals(check.path("name").asString()))
                .singleElement()
                .satisfies(ping -> {
                    assertThat(ping.path("status").asString()).isEqualTo("UP");
                    assertThat(ping.path("timedOut").asBoolean()).isFalse();
                });
    }

    @Test
    void oneCallByIdCarriesEveryComponentWithItsDetails() {
        ApiContract.Exchange report = contract.fetch(HEALTH);
        long id = newestId();

        ApiContract.Exchange call = contract.fetch(CALL.replace("{id}", String.valueOf(id)));

        assertThat(call.status()).isEqualTo(200);
        contract.assertMatches(CALL, call);
        assertThat(call.json().path("id").asLong()).isEqualTo(id);
        assertThat(call.json().path("components")).isEqualTo(report.json().path("components"));
        assertThat(call.json().at("/components/db/components").propertyNames())
                .contains("dataSource", "inventoryDataSource");
        assertThat(call.json()
                        .at("/components/db/components/dataSource/details/database")
                        .asString())
                .isNotBlank();
        assertThat(nodes(call.json().path("components")))
                .isNotEmpty()
                .allSatisfy(
                        node -> assertThat(node.path("timedOut").isBoolean()).isTrue());
    }

    @Test
    void pagesNewestFirstWithACursor() {
        long before = newestId();
        for (int i = 0; i < 3; i++) {
            contract.fetch(HEALTH);
        }

        JsonNode firstPage = api.getJson(HISTORY + "?limit=2");
        JsonNode secondPage = api.getJson(
                HISTORY + "?limit=2&cursor={cursor}", firstPage.path("next").asString());

        assertThat(firstPage
                        .path("calls")
                        .valueStream()
                        .map(row -> row.path("id").asLong()))
                .containsExactly(before + 3, before + 2);
        assertThat(secondPage.path("calls").path(0).path("id").asLong()).isEqualTo(before + 1);
    }

    @Test
    void sinceAndUntilBoundTheCallsByTheirStart() {
        long before = newestId();
        for (int i = 0; i < 3; i++) {
            contract.fetch(HEALTH);
        }
        List<JsonNode> rows = rowsAfter(api.getJson(HISTORY), before);

        JsonNode bounded = api.getJson(
                HISTORY + "?since={since}&until={until}",
                rows.get(1).path("start").asString(),
                rows.get(0).path("start").asString());

        assertThat(bounded.path("calls").valueStream().map(row -> row.path("id").asLong()))
                .containsExactly(before + 2);
    }

    @Test
    void anUnknownCallIsANotFoundProblem() {
        contract.fetch(HEALTH);
        long unknown = newestId() + 1;

        ApiContract.Exchange answer = contract.fetch(CALL.replace("{id}", String.valueOf(unknown)));

        assertThat(answer.status()).isEqualTo(404);
        contract.assertMatches(CALL, answer);
        assertThat(answer.json().path("detail").asString())
                .isEqualTo("No health call " + unknown + " in the history. It is unknown, older than 24 hours,"
                        + " beyond the 10000 kept, or from before the application restarted.");
    }

    @Test
    void readingTheHistoryIsNeitherRecordedNorTraced() {
        contract.fetch(HEALTH);
        long newest = newestId();
        int listed = api.getJson(HISTORY).path("calls").size();

        HttpHeaders list = api.headersOf(HISTORY);
        HttpHeaders call = api.headersOf(CALL.replace("{id}", String.valueOf(newest)));

        assertThat(list.containsHeader("Server-Timing")).isFalse();
        assertThat(call.containsHeader("Server-Timing")).isFalse();
        assertThat(newestId()).isEqualTo(newest);
        assertThat(api.getJson(HISTORY).path("calls").size()).isEqualTo(listed);
    }

    /** The newest call's id, a baseline to count from; where none is listed yet, one call is made first. */
    private long newestId() {
        JsonNode calls = api.getJson(HISTORY + "?limit=1").path("calls");
        if (calls.isEmpty()) {
            contract.fetch(HEALTH);
            return api.getJson(HISTORY + "?limit=1")
                    .path("calls")
                    .path(0)
                    .path("id")
                    .asLong();
        }
        return calls.path(0).path("id").asLong();
    }

    private static List<JsonNode> rowsAfter(JsonNode page, long id) {
        return page.path("calls")
                .valueStream()
                .filter(row -> row.path("id").asLong() > id)
                .toList();
    }

    /** Every component at every depth. */
    private static List<JsonNode> nodes(JsonNode components) {
        List<JsonNode> nodes = new ArrayList<>();
        components.valueStream().forEach(component -> {
            nodes.add(component);
            nodes.addAll(nodes(component.path("components")));
        });
        return nodes;
    }
}
