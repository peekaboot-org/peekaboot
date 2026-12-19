package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.microsoft.playwright.Locator;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.peekaboot.autoconfigure.HealthCheckRuns;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

/**
 * The Health tab against real calls to the health report: 52 fast ones, then one DOWN, one slow and
 * one timed out, all answered by {@code tabCheck}, a check that sleeps on its own thread. Every
 * timing keeps 2s of room: the slow call takes 1s against a 3s deadline, the timed-out one answers
 * after 5s and is reported at 3s, which stays under the 5s threshold. The context is this class's
 * own and insights is off, so no collector calls the report and the history holds exactly these
 * 55 calls. The lock keeps {@code HealthDeadlineIT} from capturing the same JVM-wide logger at
 * the same time: each restores the logger's additivity on close, and interleaved closes would
 * leave it wrong.
 */
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"peekaboot.health.timeout=3s", "peekaboot.insights.enabled=false"})
@ActiveProfiles("test")
@Import(HealthTabIT.Checks.class)
@ResourceLock("org.peekaboot.autoconfigure.HealthCheckRuns")
class HealthTabIT extends PlaywrightTestBase {

    private static final String HEALTH = "/peekaboot/api/health";

    private static final String NEWEST_THREE = HEALTH + "/history?limit=3";

    private static final String CALLS = "#health-calls tbody[data-call-id]";

    private static final int FAST_CALLS = 52;

    private static final int ALL_CALLS = FAST_CALLS + 3;

    private static final int PAGE = 50;

    private static final Duration SLOW = Duration.ofSeconds(1);

    private static final Duration HUNG = Duration.ofSeconds(5);

    private static final Duration SEED_TIMEOUT = Duration.ofSeconds(15);

    private static final String DID_NOT_ANSWER = "Peekaboot health: 'tabCheck' did not answer within 3s; reported DOWN";

    private static final String ANSWERED_UP = "Peekaboot health: 'tabCheck' answered UP after ";

    private static final Pattern SLOW_CHECK = Pattern.compile("tabCheck (\\d+\\.\\d{2})s");

    private static final String GONE = "This call is no longer in the history.";

    /** Attached once the context runs: a first Logback start in this JVM would detach an earlier appender. */
    private static LogCapture healthLog;

    private static long downId;

    private static long slowId;

    private static long timedOutId;

    @Autowired
    private ScriptedCheck tabCheck;

    @BeforeEach
    void seedTheHistoryOnce() throws IOException, InterruptedException {
        captureBrowserSignals();
        if (timedOutId != 0) {
            return;
        }
        healthLog = LogCapture.attach(HealthCheckRuns.class);
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (int i = 0; i < FAST_CALLS; i++) {
                get(client, HEALTH);
            }
            answerOnce(client, Duration.ZERO, Status.DOWN);
            answerOnce(client, SLOW, Status.UP);
            answerOnce(client, HUNG, Status.UP);
            await().atMost(SEED_TIMEOUT).until(() -> !tabCheckLines(ANSWERED_UP).isEmpty());
            JsonNode newest = readJson(get(client, NEWEST_THREE)).path("calls");
            timedOutId = newest.path(0).path("id").asLong();
            slowId = newest.path(1).path("id").asLong();
            downId = newest.path(2).path("id").asLong();
        }
    }

    @AfterAll
    static void assertOnlyTheDeadlineLinesWereLogged() {
        try {
            assertThat(healthLog.events())
                    .filteredOn(event -> event.getFormattedMessage().contains("'tabCheck'"))
                    .allSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN))
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .satisfiesExactly(
                            first -> assertThat(first).isEqualTo(DID_NOT_ANSWER),
                            second -> assertThat(second).matches(ANSWERED_UP + "\\d+ms"));
        } finally {
            healthLog.close();
        }
    }

    @Test
    void listsTheNewestCallsFirstWithDurationStatusCodeAndSlowChecks() {
        openHealth();

        List<Long> ids = listedIds();
        assertThat(ids).hasSize(PAGE).isSortedAccordingTo(Comparator.reverseOrder());
        assertThat(ids.getFirst()).isEqualTo(timedOutId);

        Locator timedOut = callRow(timedOutId);
        assertThat(seconds(cell(timedOut, "Duration").textContent())).isGreaterThanOrEqualTo(3.0);
        assertThat(cell(timedOut, "Status").locator(".pk-badge").allTextContents())
                .containsExactly("DOWN", "timed out");
        assertThat(cell(timedOut, "HTTP").textContent()).isEqualTo("503");
        assertThat(slowCheckSeconds(timedOut)).isGreaterThanOrEqualTo(3.0);

        Locator slow = callRow(slowId);
        assertThat(seconds(cell(slow, "Duration").textContent())).isGreaterThanOrEqualTo(1.0);
        assertThat(cell(slow, "Status").locator(".pk-badge").allTextContents()).containsExactly("UP");
        assertThat(cell(slow, "HTTP").textContent()).isEqualTo("200");
        assertThat(slowCheckSeconds(slow)).isGreaterThanOrEqualTo(1.0);

        Locator down = callRow(downId);
        assertThat(cell(down, "Status").locator(".pk-badge").allTextContents()).containsExactly("DOWN");
        assertThat(cell(down, "HTTP").textContent()).isEqualTo("503");
        assertThat(cell(down, "Slow checks").textContent()).isEmpty();
    }

    /** The expanded row marks a slow leaf at the threshold chosen when it opened. */
    @Test
    void aHigherThresholdEmptiesTheSlowChecksOfTheSlowCall() {
        openHealth();

        page.selectOption("#health-threshold", "5000");
        assertThat(cell(callRow(slowId), "Slow checks").textContent()).isEmpty();
        expand(slowId);
        assertThat(slowComponents(slowId)).isEmpty();

        page.selectOption("#health-threshold", "500");
        assertThat(slowCheckSeconds(callRow(slowId))).isGreaterThanOrEqualTo(1.0);
        expand(slowId);
        assertThat(slowComponents(slowId)).contains("tabCheck");
    }

    @Test
    void theProblemsFilterKeepsCallsNotUpOrTimedOut() {
        openHealth();

        page.selectOption("#health-filter", "problems");

        assertThat(listedIds()).containsExactly(timedOutId, downId);
    }

    @Test
    void theSlowFilterKeepsCallsAtOrOverTheThreshold() {
        openHealth();

        page.selectOption("#health-filter", "slow");
        assertThat(listedIds()).containsExactly(timedOutId, slowId);

        page.selectOption("#health-threshold", "5000");
        assertThat(listedIds()).isEmpty();
        assertThat(page.isVisible("#no-health-calls")).isTrue();
        assertThat(page.textContent("#no-health-calls")).isEqualTo("No calls in the last 24 hours match this filter.");
        assertThat(page.isVisible("#health-calls thead")).isFalse();
    }

    @Test
    void loadMoreShowsTheOlderCalls() {
        openHealth();

        assertThat(listedIds()).hasSize(PAGE);
        assertThat(page.textContent("#health-shown")).isEqualTo("Showing the 50 newest calls");

        page.click("#health-load-more");

        assertThat(listedIds()).hasSize(ALL_CALLS).last().isEqualTo(timedOutId - ALL_CALLS + 1);
        assertThat(page.isVisible("#health-more")).isFalse();
    }

    @Test
    void aRowExpandsInPlaceToEveryComponentNestedOnesIncluded() {
        openHealth();
        Locator toggle = callRow(timedOutId).locator(".pk-health-toggle");
        Locator detail = callRow(timedOutId).locator("tr.pk-health-detail");

        expand(timedOutId);

        assertThat(toggle.getAttribute("aria-expanded")).isEqualTo("true");
        assertThat(detail.isVisible()).isTrue();
        Locator check = component(timedOutId, "tabCheck");
        assertThat(check.locator(":scope > .pk-health-component__head .pk-badge")
                        .allTextContents())
                .contains("DOWN", "timed out");
        assertThat(check.locator(".pk-kv").allTextContents()).contains("errorTimed out after 3s");
        assertThat(dataValues(
                        component(timedOutId, "db").locator(":scope > .pk-health-components > .pk-health-component"),
                        "component"))
                .contains("dataSource", "inventoryDataSource");

        toggle.click();

        assertThat(toggle.getAttribute("aria-expanded")).isEqualTo("false");
        assertThat(detail.isVisible()).isFalse();
    }

    /** The open row, the header and both controls are the nodes they were: the refresh changed nothing they show. */
    @Test
    void aRefreshKeepsAnOpenRowAndTheChosenThresholdAndFilter() {
        openHealth();
        page.selectOption("#health-threshold", "500");
        page.selectOption("#health-filter", "slow");
        expand(slowId);
        page.evaluate("() => { window.healthHead = document.querySelector('#health-calls thead');"
                + " window.slowRow = document.querySelector('" + callSelector(slowId) + "'); }");

        refreshLeavingFocusInPlace("**/peekaboot/api/health/history**");

        assertThat(page.inputValue("#health-threshold")).isEqualTo("500");
        assertThat(page.inputValue("#health-filter")).isEqualTo("slow");
        assertThat(callRow(slowId).locator(".pk-health-toggle").getAttribute("aria-expanded"))
                .isEqualTo("true");
        assertThat(callRow(slowId).locator("tr.pk-health-detail").isVisible()).isTrue();
        assertThat(page.evaluate("() => document.querySelector('#health-calls thead') === window.healthHead"
                        + " && document.querySelector('" + callSelector(slowId) + "') === window.slowRow"))
                .isEqualTo(true);
    }

    /**
     * A listed call leaves the history only by ageing out or by the cap, neither reachable here, so
     * the row is rendered for an id the history never held: ids rise by one per call and no call
     * follows the seeding. The 404 is the server's own.
     */
    @Test
    void aCallNoLongerInTheHistorySaysSoWhenExpanded() {
        long unheld = timedOutId + 1000;

        Object loaded = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {"
                        + " const {createClient} = await load('shared/api.js');"
                        + " const id = Number(arg);"
                        + " const client = createClient();"
                        + " const panel = document.createElement('div');"
                        + " const more = document.createElement('div');"
                        + " more.id = 'health-more';"
                        + " for (const [tag, id] of [['span', 'health-shown'], ['button', 'health-load-more']]) {"
                        + "   const part = document.createElement(tag); part.id = id; more.append(part); }"
                        + " for (const [tag, id] of [['table', 'health-calls'], ['p', 'no-health-calls']]) {"
                        + "   const part = document.createElement(tag); part.id = id; panel.append(part); }"
                        + " panel.append(more);"
                        + " document.body.append(panel);"
                        + " m.createHealthTable(panel, {client, display: () => ({locale: 'en-US'})}).render("
                        + "   [{id, start: new Date().toISOString(), durationMs: 5, status: 'UP', httpStatus: 200,"
                        + "     timedOut: false, checks: []}],"
                        + "   {thresholdMs: 1000, filter: 'all'});"
                        + " return m.loadCallDetail(client, id);"
                        + "})()",
                String.valueOf(unheld));

        assertThat(loaded).isEqualTo(Map.of("gone", true));
        expand(unheld);
        assertThat(callRow(unheld).locator("tr.pk-health-detail").textContent()).isEqualTo(GONE);
    }

    private void openHealth() {
        openDashboard();
        dashboard.openTab("health");
    }

    /** Clicks the row's toggle open and waits for the detail it fetches. */
    private void expand(long id) {
        callRow(id).locator(".pk-health-toggle").click();
        callRow(id)
                .locator("tr.pk-health-detail")
                .locator(".pk-health-components, .pk-note")
                .first()
                .waitFor();
    }

    private List<Long> listedIds() {
        return dataValues(page.locator(CALLS), "callId").stream()
                .map(Long::valueOf)
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static List<String> dataValues(Locator elements, String key) {
        return (List<String>) elements.evaluateAll("(elements, key) => elements.map(e => e.dataset[key])", key);
    }

    private static String callSelector(long id) {
        return "#health-calls tbody[data-call-id=\"" + id + "\"]";
    }

    private Locator callRow(long id) {
        return page.locator(callSelector(id));
    }

    /** The cell of the call's row under the column headed {@code header}; column order is not a contract. */
    private Locator cell(Locator call, String header) {
        List<String> headers = page.locator("#health-calls thead th").allTextContents().stream()
                .map(String::trim)
                .toList();
        int index = headers.indexOf(header);
        assertThat(index).as("column '%s' among %s", header, headers).isNotNegative();
        return call.locator("tr.pk-health-call > td").nth(index);
    }

    /** The one slow check a row names, which must be tabCheck, in seconds. */
    private double slowCheckSeconds(Locator call) {
        String text = cell(call, "Slow checks").textContent();
        Matcher slowCheck = SLOW_CHECK.matcher(text);
        assertThat(slowCheck.matches()).as("slow checks '%s'", text).isTrue();
        return Double.parseDouble(slowCheck.group(1));
    }

    private static double seconds(String duration) {
        assertThat(duration).matches("\\d+\\.\\d{2}s");
        return Double.parseDouble(duration.substring(0, duration.length() - 1));
    }

    /** The top-level component of the call's expanded row named {@code name}. */
    private Locator component(long id, String name) {
        return callRow(id)
                .locator("tr.pk-health-detail td > .pk-health-components > [data-component=\"" + name + "\"]");
    }

    private List<String> slowComponents(long id) {
        return dataValues(callRow(id).locator(".pk-health-component--slow"), "component");
    }

    private void answerOnce(HttpClient client, Duration delay, Status status) throws IOException, InterruptedException {
        tabCheck.answer(delay, status);
        try {
            get(client, HEALTH);
        } finally {
            tabCheck.reset();
        }
    }

    private String get(HttpClient client, String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    private static List<String> tabCheckLines(String prefix) {
        return healthLog.events().stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.startsWith(prefix) && message.contains("'tabCheck'"))
                .toList();
    }

    /** A check that answers with the status the test set, after the delay it set, sleeping on the check's own thread. */
    static final class ScriptedCheck implements HealthIndicator {

        private volatile Duration delay = Duration.ZERO;

        private volatile Status status = Status.UP;

        @Override
        public Health health() {
            Duration answerAfter = delay;
            Status answer = status;
            try {
                Thread.sleep(answerAfter);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Health.down().build();
            }
            return Health.status(answer).build();
        }

        void answer(Duration answerAfter, Status answer) {
            delay = answerAfter;
            status = answer;
        }

        void reset() {
            answer(Duration.ZERO, Status.UP);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Checks {

        @Bean
        ScriptedCheck tabCheckHealthIndicator() {
            return new ScriptedCheck();
        }
    }
}
