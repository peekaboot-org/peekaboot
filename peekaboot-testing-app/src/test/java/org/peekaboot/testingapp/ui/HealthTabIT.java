package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Route;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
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
 * after 5s and is reported at 3s. The context is this class's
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

    /** Draws the DOWN call's mark clear of the fast ones, which a warm JVM all answers within a millisecond. */
    private static final Duration BRIEF = Duration.ofMillis(100);

    private static final Duration SLOW = Duration.ofSeconds(1);

    /** Above every call and check of a seeding that went to plan; a test derives what a stalled one changes. */
    private static final int HIGH_THRESHOLD_MS = 5000;

    private static final Duration HUNG = Duration.ofSeconds(5);

    private static final Duration SEED_TIMEOUT = Duration.ofSeconds(15);

    private static final Duration REPAINT_TIMEOUT = Duration.ofSeconds(5);

    private static final String DID_NOT_ANSWER = "Peekaboot health: 'tabCheck' did not answer within 3s; reported DOWN";

    private static final String ANSWERED_UP = "Peekaboot health: 'tabCheck' answered UP after ";

    private static final Pattern SLOW_CHECK = Pattern.compile("(?:^|, )tabCheck (\\d+\\.\\d{2})s(?=, |$)");

    private static final String GONE = "This call is no longer in the history.";

    private static final String CHART = "#health-chart";

    /** CSS px around a mark that hold all of its ink: the largest point is 10 across with a 2 wide stroke. */
    private static final int POINT_REACH = 7;

    /** The blank page the chart module is mounted on has no tokens, so the chart draws with this fallback of --pk-text-muted. */
    private static final String MUTED_LIGHT_FALLBACK = "#626c79";

    private static final Map<String, String> CLASS_TOKENS = Map.of(
            "healthy", "--pk-text-muted",
            "slow", "--pk-warning-text",
            "problem", "--pk-danger",
            "timed-out", "--pk-danger");

    /** The order the chart draws the classes in, the last on top. */
    private static final List<String> DRAW_ORDER = List.of("healthy", "slow", "problem", "timed-out");

    private static final Map<String, Integer> POINT_SIZES =
            Map.of("healthy", 5, "slow", 8, "problem", 8, "timed-out", 10);

    /** Far under what the dashed line inks across a fifth of the plot, far over a stray antialiased pixel. */
    private static final int LINE_MIN_PIXELS = 20;

    /** Per channel, wide enough for the antialiased edge of a dashed line and the rounding of unpremultiplied alpha. */
    private static final int COLOUR_TOLERANCE = 24;

    /**
     * What the chart canvas holds in a box of CSS px inside {@code .u-over}, centred on ({@code x}, {@code y}):
     * the pixel at the centre and every inked pixel in the box counted by its "r,g,b,a". The canvas is
     * mapped by its own size, so the device pixel ratio and the plot's offset in the canvas do not matter.
     * It reads a copy, as the plot's own context was not made for readbacks and the browser warns of that.
     */
    private static final String PAINT_AROUND = "({x, y, halfWidth, halfHeight}) => {"
            + " const canvas = document.querySelector('#health-chart canvas');"
            + " const over = document.querySelector('#health-chart .u-over');"
            + " const canvasBox = canvas.getBoundingClientRect(), overBox = over.getBoundingClientRect();"
            + " const scale = canvas.width / canvasBox.width;"
            + " const cx = Math.round((overBox.left - canvasBox.left + x) * scale);"
            + " const cy = Math.round((overBox.top - canvasBox.top + y) * scale);"
            + " const rx = Math.ceil(halfWidth * scale), ry = Math.ceil(halfHeight * scale);"
            + " const copy = document.createElement('canvas');"
            + " copy.width = canvas.width; copy.height = canvas.height;"
            + " const context = copy.getContext('2d', {willReadFrequently: true});"
            + " context.drawImage(canvas, 0, 0);"
            + " const key = pixel => pixel.join(',');"
            + " const counts = {};"
            + " const box = context.getImageData(cx - rx, cy - ry, 2 * rx + 1, 2 * ry + 1).data;"
            + " for (let i = 0; i < box.length; i += 4) {"
            + "   if (box[i + 3] > 0) { const k = key(box.slice(i, i + 4)); counts[k] = (counts[k] ?? 0) + 1; } }"
            + " return {centre: [...context.getImageData(cx, cy, 1, 1).data], counts};"
            + "}";

    /** Builds the panel parts health-table.js binds to and makes {@code table} on them, with {@code client} and {@code panel}. */
    private static final String MOUNT_TABLE = " const {createClient} = await load('shared/api.js');"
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
            + " const table = m.createHealthTable(panel, {client, display: () => ({locale: 'en-US'})});";

    /** {@link #MOUNT_TABLE} with 600 calls drawn newest first, 12 pages, and helpers to count, find and await rows. */
    private static final String MOUNT_LONG_TABLE = MOUNT_TABLE
            + " const calls = Array.from({length: 600}, (_, i) => ({id: 600 - i, start: new Date(Date.now() - i * 1000).toISOString(),"
            + "   durationMs: 5, status: 'UP', httpStatus: 200, timedOut: false, checks: []}));"
            + " const options = {thresholdMs: 1000, filter: 'all'};"
            + " table.render(calls, options);"
            + " const frame = () => new Promise(resolve => requestAnimationFrame(() => resolve()));"
            + " const rowCount = () => panel.querySelectorAll('tbody[data-call-id]').length;"
            + " const openIds = () => [...panel.querySelectorAll('.pk-health-toggle[aria-expanded=true]')]"
            + "   .map(toggle => Number(toggle.closest('tbody').dataset.callId));"
            + " const untilOpen = async id => { while (!openIds().includes(id)) await frame(); };";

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
            answerOnce(client, BRIEF, Status.DOWN);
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
    void listsTheNewestCallsFirstWithDurationStatusCodeAndSlowChecks() throws IOException, InterruptedException {
        Map<Long, JsonNode> history = historyById();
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
        assertThat(slowCheckNames(down))
                .doesNotContain("tabCheck")
                .containsExactlyInAnyOrderElementsOf(checksAtOrOver(history.get(downId), SLOW.toMillis()));
    }

    /** UNKNOWN and a status of the application's own read muted, in the row and in its detail, as on Overview. */
    @Test
    void aStatusOtherThanUpDownOrOutOfServiceReadsMuted() {
        Object variants = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {"
                        + MOUNT_TABLE
                        + " table.render("
                        + "   [{id: 1, start: new Date().toISOString(), durationMs: 5, status: 'UNKNOWN', httpStatus: 200,"
                        + "     timedOut: false, checks: []}],"
                        + "   {thresholdMs: 1000, filter: 'all'});"
                        + " const detail = document.createElement('div');"
                        + " m.renderCallDetail(detail, {call: {components: {custom: {status: 'DEGRADED', durationMs: 1}}}},"
                        + "   {thresholdMs: 1000, locale: 'en-US'});"
                        + " return [...panel.querySelectorAll('.pk-health-call .pk-badge'), ...detail.querySelectorAll('.pk-badge')]"
                        + "   .map(badge => `${badge.textContent} ${badge.className}`);"
                        + "})()");

        assertThat(variants)
                .isEqualTo(List.of("UNKNOWN pk-badge pk-badge--muted", "DEGRADED pk-badge pk-badge--muted"));
    }

    /** The expanded row marks a slow leaf at the threshold chosen when it opened. */
    @Test
    void aHigherThresholdEmptiesTheSlowChecksOfTheSlowCall() throws IOException, InterruptedException {
        List<String> overFiveSeconds = checksAtOrOver(historyById().get(slowId), HIGH_THRESHOLD_MS);
        openHealth();

        page.selectOption("#health-threshold", String.valueOf(HIGH_THRESHOLD_MS));
        assertThat(slowCheckNames(callRow(slowId))).containsExactlyInAnyOrderElementsOf(overFiveSeconds);
        expand(slowId);
        assertThat(slowComponents(slowId))
                .containsExactlyInAnyOrderElementsOf(overFiveSeconds.stream()
                        .map(path -> path.substring(path.lastIndexOf('/') + 1))
                        .toList());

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

    /** Any call may take a second, so the calls listed are the ones whose own duration reached it. */
    @Test
    void theSlowFilterKeepsCallsAtOrOverTheThreshold() throws IOException, InterruptedException {
        List<Long> slowCalls = callIdsAtOrOver(SLOW.toMillis());
        List<Long> overFiveSeconds = callIdsAtOrOver(HIGH_THRESHOLD_MS);
        openHealth();

        page.selectOption("#health-filter", "slow");
        assertThat(listedIds()).contains(timedOutId, slowId).isEqualTo(slowCalls);

        page.selectOption("#health-threshold", String.valueOf(HIGH_THRESHOLD_MS));
        assertThat(listedIds()).isEqualTo(overFiveSeconds);
        assertThat(page.isVisible("#no-health-calls")).isEqualTo(overFiveSeconds.isEmpty());
        assertThat(page.textContent("#no-health-calls")).isEqualTo("No calls in the last 24 hours match this filter.");
        assertThat(page.isVisible("#health-calls thead")).isEqualTo(!overFiveSeconds.isEmpty());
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

    /** A call far down is reached a chunk of rows per frame, so one frame never builds them all. */
    @Test
    void revealingAFarCallGrowsTheRowsAChunkPerFrameThenOpensIt() {
        Object revealed = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {"
                        + MOUNT_LONG_TABLE
                        + " table.reveal(1);"
                        + " const rowsOnReturn = rowCount();"
                        + " const openOnReturn = openIds();"
                        + " await untilOpen(1);"
                        + " return {rowsOnReturn, openOnReturn, rows: rowCount(), open: openIds()};"
                        + "})()");

        Map<?, ?> result = (Map<?, ?>) revealed;
        assertThat(((Number) result.get("rowsOnReturn")).intValue())
                .isGreaterThan(PAGE)
                .isLessThan(600);
        assertThat(result.get("openOnReturn")).isEqualTo(List.of());
        assertThat(result.get("rows")).isEqualTo(600);
        assertThat(result.get("open")).isEqualTo(List.of(1));
    }

    @Test
    void revealingABuiltCallOpensItBeforeReturning() {
        Object open = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {" + MOUNT_LONG_TABLE + " table.reveal(591); return openIds(); })()");

        assertThat(open).isEqualTo(List.of(591));
    }

    /** A filter or threshold change takes the table back to one page, and a reveal that was growing it must not undo that. */
    @Test
    void aRenderDuringARevealStopsIt() {
        Object result = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {"
                        + MOUNT_LONG_TABLE
                        + " table.reveal(1);"
                        + " table.render(calls, {thresholdMs: 2000, filter: 'all'});"
                        + " for (let i = 0; i < 3; i++) await frame();"
                        + " return {rows: rowCount(), open: openIds()};"
                        + "})()");

        assertThat(result).isEqualTo(Map.of("rows", PAGE, "open", List.of()));
    }

    /** The 30 s refresh or the Refresh button can land while the rows grow: the reveal goes on to its call. */
    @Test
    void aRenderWithTheSameSettingsDuringARevealDoesNotStopIt() {
        Object result = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {"
                        + MOUNT_LONG_TABLE
                        + " table.reveal(1);"
                        + " const rowsBefore = rowCount();"
                        + " table.render([...calls], options);"
                        + " for (let i = 0; i < 10 && !openIds().includes(1); i++) await frame();"
                        + " return {rowsBefore, rows: rowCount(), open: openIds()};"
                        + "})()");

        Map<?, ?> map = (Map<?, ?>) result;
        assertThat(((Number) map.get("rowsBefore")).intValue()).isLessThan(600);
        assertThat(map.get("rows")).isEqualTo(600);
        assertThat(map.get("open")).isEqualTo(List.of(1));
    }

    @Test
    void aFailureDuringARevealStopsIt() {
        Object result = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {"
                        + MOUNT_LONG_TABLE
                        + " const errors = [];"
                        + " window.addEventListener('error', event => errors.push(event.message));"
                        + " const warn = console.warn; console.warn = () => {};"
                        + " table.reveal(1);"
                        + " table.showFailure(new Error('HTTP 500'));"
                        + " console.warn = warn;"
                        + " for (let i = 0; i < 3; i++) await frame();"
                        + " return {note: panel.querySelector('#no-health-calls').textContent,"
                        + "   hidden: panel.querySelector('#health-calls').hidden, open: openIds(), errors};"
                        + "})()");

        assertThat(result)
                .isEqualTo(Map.of(
                        "note",
                        "Failed to load the health history: HTTP 500",
                        "hidden",
                        true,
                        "open",
                        List.of(),
                        "errors",
                        List.of()));
    }

    /** The newer reveal wins: the older, further one stops where it was and never opens its row. */
    @Test
    void aSecondRevealSupersedesTheFirst() {
        Object result = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {"
                        + MOUNT_LONG_TABLE
                        + " table.reveal(1);"
                        + " table.reveal(251);"
                        + " await untilOpen(251);"
                        + " for (let i = 0; i < 3; i++) await frame();"
                        + " return {rows: rowCount(), open: openIds()};"
                        + "})()");

        assertThat(result).isEqualTo(Map.of("rows", 350, "open", List.of(251)));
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

    @Test
    void aDetailThatFailedToLoadIsFetchedAgainWhenTheRowReopens() {
        List<String> warnings = new CopyOnWriteArrayList<>();
        page.onConsoleMessage(message -> {
            if ("warning".equals(message.type())) {
                warnings.add(message.text());
            }
        });
        AtomicInteger requests = new AtomicInteger();
        page.route("**/peekaboot/api/health/history/" + slowId, route -> {
            if (requests.getAndIncrement() == 0) {
                route.fulfill(new Route.FulfillOptions().setStatus(500));
            } else {
                route.resume();
            }
        });
        openHealth();

        expand(slowId);
        assertThat(callRow(slowId).locator("tr.pk-health-detail").textContent())
                .isEqualTo("Failed to load the call: HTTP 500");
        page.waitForCondition(() -> warnings.stream().anyMatch(text -> text.startsWith("Health call unavailable:")));

        callRow(slowId).locator(".pk-health-toggle").click();
        expand(slowId);

        assertThat(component(slowId, "tabCheck").count()).isEqualTo(1);
        assertThat(requests).hasValue(2);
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

    /** The next answer lists the calls again, so the table a failure made serves the refresh. */
    @Test
    void aHistoryThatFailedToLoadSaysSoInPlaceOfTheTable() {
        Predicate<String> history = url -> url.contains(HEALTH + "/history?");
        page.route(history, route -> route.fulfill(new Route.FulfillOptions().setStatus(500)));

        openHealth();

        assertThat(page.textContent("#no-health-calls")).isEqualTo("Failed to load the health history: HTTP 500");
        assertThat(page.isVisible("#health-calls")).isFalse();
        assertThat(page.isVisible("#health-more")).isFalse();

        page.unroute(history);
        refreshLeavingFocusInPlace("**/peekaboot/api/health/history**");

        assertThat(page.isVisible("#no-health-calls")).isFalse();
        assertThat(listedIds()).hasSize(PAGE);
    }

    /** The filter and the threshold redraw the table from the calls it holds, which are none until a load succeeds. */
    @Test
    void aFilterOrThresholdChangeAfterAFailedLoadKeepsTheFailure() {
        Predicate<String> history = url -> url.contains(HEALTH + "/history?");
        page.route(history, route -> route.fulfill(new Route.FulfillOptions().setStatus(500)));
        openHealth();
        String failure = "Failed to load the health history: HTTP 500";

        page.selectOption("#health-filter", "problems");
        assertThat(page.textContent("#no-health-calls")).isEqualTo(failure);
        page.selectOption("#health-threshold", "500");
        assertThat(page.textContent("#no-health-calls")).isEqualTo(failure);
        assertThat(page.isVisible("#no-health-calls")).isTrue();
        assertThat(page.isVisible("#health-calls")).isFalse();

        page.unroute(history);
        refreshLeavingFocusInPlace("**/peekaboot/api/health/history**");

        assertThat(page.isVisible("#no-health-calls")).isFalse();
        assertThat(listedIds()).containsExactly(timedOutId, downId);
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
                        + MOUNT_TABLE
                        + " const id = Number(arg);"
                        + " table.render("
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

    /** A group takes as long as its slowest check, so marking it too would repeat the check. */
    @Test
    void aGroupIsNeverMarkedSlowOnlyTheChecksInIt() {
        Object slow = importModule(
                "dashboard/tabs/health-table.js",
                "(() => {"
                        + " const target = document.createElement('div');"
                        + " m.renderCallDetail(target, {call: {components: {db: {status: 'UP', durationMs: 2000, components: {"
                        + "   primary: {status: 'UP', durationMs: 2000}, replica: {status: 'UP', durationMs: 5}}}}}},"
                        + "   {thresholdMs: 1000, locale: 'en-US'});"
                        + " return [...target.querySelectorAll('.pk-health-component--slow')].map(e => e.dataset.component);"
                        + "})()");

        assertThat(slow).isEqualTo(List.of("primary"));
    }

    @Test
    void anEmptyHistorySaysSoWhateverTheFilter() {
        Object shown = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {"
                        + MOUNT_TABLE
                        + " const note = panel.querySelector('#no-health-calls');"
                        + " return ['all', 'problems', 'slow'].map(filter => {"
                        + "   table.render([], {thresholdMs: 1000, filter});"
                        + "   return `${filter}: ${note.hidden ? '' : note.textContent}"
                        + " table ${panel.querySelector('#health-calls').hidden ? 'hidden' : 'shown'}`; });"
                        + "})()");

        String empty = "No calls to /peekaboot/api/health in the last 24 hours. table hidden";
        assertThat(shown).isEqualTo(List.of("all: " + empty, "problems: " + empty, "slow: " + empty));
    }

    /** Two loads of one call at once, as a row rebuilt by a threshold change can start: the first is overtaken. */
    @Test
    void anOvertakenLoadOfACallAnswersNothing() {
        Object loaded = importModule(
                "dashboard/tabs/health-table.js",
                "(async () => {"
                        + " const {createClient} = await load('shared/api.js');"
                        + " const client = createClient();"
                        + " const first = m.loadCallDetail(client, arg);"
                        + " const second = m.loadCallDetail(client, arg);"
                        + " return [await first, String((await second).call.id)];"
                        + "})()",
                String.valueOf(slowId));

        assertThat(loaded).isEqualTo(Arrays.asList(null, String.valueOf(slowId)));
    }

    /** A seeded call has the class it was made for; any other takes the class its own API fields give it. */
    @Test
    void eachCallIsAMarkOfItsClass() throws IOException, InterruptedException {
        Map<Long, JsonNode> history = historyById();
        openHealthChart();

        Map<Long, Mark> marks = marks();

        assertThat(marks.keySet())
                .containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(timedOutId - ALL_CALLS + 1, timedOutId)
                        .boxed()
                        .toList());
        assertThat(marks.get(timedOutId).callClass()).isEqualTo("timed-out");
        assertThat(marks.get(downId).callClass()).isEqualTo("problem");
        assertThat(marks.get(slowId).callClass()).isEqualTo("slow");
        marks.forEach((id, mark) ->
                assertThat(mark.callClass()).as("call %d", id).isEqualTo(classAt(history.get(id), SLOW.toMillis())));
        assertEachClassIsPaintedInItsColour(marks);
    }

    @Test
    void eachClassIsDrawnInItsOwnPointStyle() {
        openHealthCatchingThePlot();

        assertThat(drawnPointStyles()).isEqualTo(pointStylesOfTheTheme());
        assertEachClassIsPaintedInItsColour(marks());
    }

    @Test
    void aThemeSwitchRedrawsThePointsInTheNewThemesColours() {
        openHealthCatchingThePlot();
        assertThat(page.getAttribute("html", "data-theme")).isEqualTo("light");
        List<String> light = pointStylesOfTheTheme();

        page.click("#theme-toggle");

        assertThat(page.getAttribute("html", "data-theme")).isEqualTo("dark");
        assertThat(pointStylesOfTheTheme()).isNotEqualTo(light);
        assertThat(drawnPointStyles()).isEqualTo(pointStylesOfTheTheme());
        // the rebuilt plot is drawn a moment after the attribute changes
        await().atMost(REPAINT_TIMEOUT).untilAsserted(() -> assertEachClassIsPaintedInItsColour(marks()));
    }

    @Test
    void theThresholdLineAndTheMarksFollowTheChoice() {
        openHealthChart();
        double plotHeight = page.locator(CHART + " .u-over").boundingBox().height;

        double atOneSecond = thresholdY();
        assertThat(marks().get(slowId).callClass()).isEqualTo("slow");
        assertThat(atOneSecond).isStrictlyBetween(0.0, plotHeight);
        assertThat(centreIsPaintedIn(marks().get(slowId), "--pk-warning-text")).isTrue();
        assertThat(thresholdLineIsPaintedAt(atOneSecond)).isTrue();

        page.selectOption("#health-threshold", "5000");
        awaitMarkClass(slowId, "healthy");
        double atFiveSeconds = thresholdY();
        assertThat(atFiveSeconds).isLessThan(atOneSecond).isStrictlyBetween(0.0, plotHeight);
        assertThat(centreIsPaintedIn(marks().get(slowId), "--pk-text-muted")).isTrue();
        assertThat(thresholdLineIsPaintedAt(atFiveSeconds)).isTrue();
        assertThat(thresholdLineIsPaintedAt(atOneSecond)).isFalse();

        page.selectOption("#health-threshold", "500");
        awaitMarkClass(slowId, "slow");
        double atHalfASecond = thresholdY();
        assertThat(atHalfASecond).isGreaterThan(atOneSecond).isStrictlyBetween(0.0, plotHeight);
        assertThat(centreIsPaintedIn(marks().get(slowId), "--pk-warning-text")).isTrue();
        assertThat(thresholdLineIsPaintedAt(atHalfASecond)).isTrue();
        assertThat(thresholdLineIsPaintedAt(atFiveSeconds)).isFalse();
    }

    /**
     * Fed only the fast calls, every one under a tenth of the 5s threshold, the chart still reaches up to
     * the line rather than fitting the calls alone. A real call can take longer, so the fast ones are
     * picked by their own durations.
     */
    @Test
    void theThresholdLineStaysInsideThePlotAboveEveryCall() {
        assertThresholdLineInsideThePlot(
                "(await (await load('shared/api.js')).createClient().get('/api/health/history', {params: {limit: 10000}}))"
                        + ".calls.filter(call => call.status === 'UP' && call.durationMs < 500)",
                5000);
    }

    /** Every call at or over the 1s threshold, the one at exactly 1s on the line. */
    @Test
    void theThresholdLineStaysInsideThePlotBelowEveryCall() {
        assertThresholdLineInsideThePlot(
                "[1000, 1500, 4000].map((durationMs, i) => ({id: i + 1,"
                        + " start: new Date(Date.now() - (i + 1) * 60000).toISOString(), durationMs,"
                        + " status: 'UP', httpStatus: 200, timedOut: false, checks: []}))",
                1000);
    }

    /** A browser whose clock runs behind the application's meets calls dated after its own now. */
    @Test
    void aCallNewerThanTheBrowsersClockStaysInsideThePlot() {
        importModule(
                "dashboard/tabs/health-chart.js",
                "(async () => {"
                        + " const now = Date.now();"
                        + " const calls = [20, 1, -60].map((minutes, i) => ({id: i + 1,"
                        + "   start: new Date(now + minutes * 60000).toISOString(), durationMs: 50,"
                        + "   status: 'UP', httpStatus: 200, timedOut: false, checks: []}));"
                        + " const mount = document.createElement('div');"
                        + " mount.id = 'health-chart';"
                        + " mount.style.width = '600px';"
                        + " document.body.append(mount);"
                        + " await m.createHealthChart(mount, {dateOptions: () => ({locale: 'en-US'}), onSelect() {}})"
                        + "   .setCalls(calls, 1000, now);"
                        + " await new Promise(resolve => setTimeout(resolve));"
                        + "})()");

        // uPlot's stylesheet arrives after the script it is injected with, and places the plot over the canvas
        page.waitForFunction(
                "() => getComputedStyle(document.querySelector('#health-chart .u-over')).position === 'absolute'");
        double plotWidth = page.locator(CHART + " .u-over").boundingBox().width;
        Map<Long, Mark> marks = marks();
        assertThat(marks).hasSize(3);
        // a half pixel for the readback's rounding
        marks.forEach((id, mark) -> assertThat(mark.x()).as("call %d", id).isBetween(0.0, plotWidth + 0.5));
        assertThat(paintAround(marks.get(1L).x(), marks.get(1L).y(), POINT_REACH, POINT_REACH)
                        .pixelsNear(rgbOfColour(MUTED_LIGHT_FALLBACK)))
                .as("the newest call is drawn")
                .isPositive();
    }

    @Test
    void clickingAMarkExpandsItsRow() {
        openHealthChart();
        page.selectOption("#health-filter", "problems");
        assertThat(listedIds()).doesNotContain(slowId);
        Locator plot = page.locator(CHART + " .u-over");
        Mark slow = marks().get(slowId);

        // the newest calls sit on the plot's right edge, half outside it
        plot.click(new Locator.ClickOptions().setPosition(Math.min(slow.x(), plot.boundingBox().width - 1), slow.y()));

        Locator detail = callRow(slowId).locator("tr.pk-health-detail");
        detail.locator("td > .pk-health-components").waitFor();
        assertThat(page.inputValue("#health-filter")).isEqualTo("all");
        assertThat(callRow(slowId).locator(".pk-health-toggle").getAttribute("aria-expanded"))
                .isEqualTo("true");
        assertThat(detail.isVisible()).isTrue();
    }

    /** A refresh failed while a filter hides the call: its row was never built, and the table is hidden anyway. */
    @Test
    void clickingAMarkWhileTheHistoryFailureIsShownChangesNothing() {
        List<String> pageErrors = new CopyOnWriteArrayList<>();
        page.onPageError(pageErrors::add);
        openHealthChart();
        page.selectOption("#health-filter", "problems");
        Locator plot = page.locator(CHART + " .u-over");
        Mark slow = marks().get(slowId);
        page.route(
                url -> url.contains(HEALTH + "/history?"),
                route -> route.fulfill(new Route.FulfillOptions().setStatus(500)));
        refreshLeavingFocusInPlace("**/peekaboot/api/health/history**");
        String failure = "Failed to load the health history: HTTP 500";
        assertThat(page.textContent("#no-health-calls")).isEqualTo(failure);

        plot.click(new Locator.ClickOptions().setPosition(Math.min(slow.x(), plot.boundingBox().width - 1), slow.y()));
        page.evaluate("() => new Promise(resolve => setTimeout(resolve))");

        assertThat(pageErrors).isEmpty();
        assertThat(page.textContent("#no-health-calls")).isEqualTo(failure);
        assertThat(page.isVisible("#health-calls")).isFalse();
    }

    @Test
    void aChartThatCannotBeDrawnLeavesTheTableAndWarns() {
        List<String> pageErrors = new CopyOnWriteArrayList<>();
        page.onPageError(pageErrors::add);
        List<String> warnings = new CopyOnWriteArrayList<>();
        page.onConsoleMessage(message -> {
            if ("warning".equals(message.type())) {
                warnings.add(message.text());
            }
        });
        openDashboard();
        importModuleIntoOpenPage(
                "shared/uplot.js",
                "(async () => { await m.ensureUplot();"
                        + " window.uPlot = new Proxy(window.uPlot, {construct() { throw new Error('no canvas'); }}); })()",
                null);

        dashboard.openTab("health");
        page.evaluate("() => new Promise(resolve => setTimeout(resolve))");

        assertThat(listedIds()).hasSize(PAGE);
        assertThat(pageErrors).isEmpty();
        page.waitForCondition(
                () -> warnings.stream().anyMatch(text -> text.startsWith("Health chart could not be drawn:")));
    }

    private void openHealth() {
        openDashboard();
        dashboard.openTab("health");
    }

    private void openHealthChart() {
        openHealth();
        page.waitForSelector(CHART + "[data-marks]");
    }

    /** Opens the chart with its uPlot instance on {@code window.healthPlot}, by wrapping the constructor first. */
    private void openHealthCatchingThePlot() {
        openDashboard();
        importModuleIntoOpenPage(
                "shared/uplot.js",
                "(async () => {"
                        + " await m.ensureUplot();"
                        + " const RealUplot = window.uPlot;"
                        + " window.uPlot = new Proxy(RealUplot, {construct(target, args) {"
                        + "   return window.healthPlot = Reflect.construct(target, args); }}); })()",
                null);
        dashboard.openTab("health");
        page.waitForSelector(CHART + "[data-marks]");
    }

    /**
     * Reads the canvas at a mark of every class in {@code marks}: a filled point has its
     * class's colour at its centre, the hollow timed-out one has none there and its colour around.
     */
    private void assertEachClassIsPaintedInItsColour(Map<Long, Mark> marks) {
        marks.values().stream().map(Mark::callClass).distinct().forEach(callClass -> {
            String token = CLASS_TOKENS.get(callClass);
            Mark mark = cleanCentreMark(marks, callClass);
            Paint paint = paintAround(mark.x(), mark.y(), POINT_REACH, POINT_REACH);
            assertThat(paint.pixelsNear(rgbOf(token)))
                    .as("%s mark: ink near %s", callClass, token)
                    .isPositive();
            assertThat(paint.centreIsNear(rgbOf(token)))
                    .as("%s mark: its centre is filled", callClass)
                    .isEqualTo(!"timed-out".equals(callClass));
        });
    }

    /**
     * A mark of {@code callClass} whose centre no other mark covers: those of a class drawn after it
     * cover a filled point, any other mark covers the hollow one's.
     */
    private static Mark cleanCentreMark(Map<Long, Mark> marks, String callClass) {
        boolean hollow = "timed-out".equals(callClass);
        int drawnAt = DRAW_ORDER.indexOf(callClass);
        return marks.values().stream()
                .filter(mark -> mark.callClass().equals(callClass))
                .filter(mark -> marks.values().stream()
                        .filter(other -> !other.equals(mark))
                        .filter(other -> hollow || DRAW_ORDER.indexOf(other.callClass()) > drawnAt)
                        .allMatch(other -> Math.hypot(other.x() - mark.x(), other.y() - mark.y())
                                > POINT_SIZES.get(other.callClass()) / 2.0 + 1))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "every %s mark has another mark over its centre: %s".formatted(callClass, marks.values())));
    }

    private boolean centreIsPaintedIn(Mark mark, String token) {
        return paintAround(mark.x(), mark.y(), 0, 0).centreIsNear(rgbOf(token));
    }

    /** Whether the dashed line is inked along the empty left of the plot at {@code y} (CSS px inside .u-over). */
    private boolean thresholdLineIsPaintedAt(double y) {
        double plotWidth = page.locator(CHART + " .u-over").boundingBox().width;
        return paintAround(plotWidth / 4, y, plotWidth / 5, 1).pixelsNear(rgbOf("--pk-warning-text")) > LINE_MIN_PIXELS;
    }

    private Paint paintAround(double x, double y, double halfWidth, double halfHeight) {
        @SuppressWarnings("unchecked")
        Map<String, Object> paint = (Map<String, Object>)
                page.evaluate(PAINT_AROUND, Map.of("x", x, "y", y, "halfWidth", halfWidth, "halfHeight", halfHeight));
        return new Paint(toRgba((List<?>) paint.get("centre")), (Map<?, ?>) paint.get("counts"));
    }

    /** What the browser makes of the design token {@code name}, as r, g, b, a drawn on a canvas. */
    private List<Integer> rgbOf(String name) {
        return rgbOfColour((String) page.evaluate(
                "name => getComputedStyle(document.documentElement).getPropertyValue(name).trim()", name));
    }

    private List<Integer> rgbOfColour(String colour) {
        List<?> rgba = (List<?>) page.evaluate(
                "colour => { const canvas = document.createElement('canvas'); canvas.width = canvas.height = 1;"
                        + " const context = canvas.getContext('2d'); context.fillStyle = colour;"
                        + " context.fillRect(0, 0, 1, 1); return [...context.getImageData(0, 0, 1, 1).data]; }",
                colour);
        return toRgba(rgba);
    }

    private static List<Integer> toRgba(List<?> channels) {
        return channels.stream().map(channel -> ((Number) channel).intValue()).toList();
    }

    private static boolean near(List<Integer> pixel, List<Integer> rgb) {
        return pixel.get(3) >= 100
                && IntStream.range(0, 3)
                        .allMatch(channel -> Math.abs(pixel.get(channel) - rgb.get(channel)) <= COLOUR_TOLERANCE);
    }

    /** Each point series of the caught plot as {@code <label> stroke=.. fill=.. size=.. width=..}. */
    @SuppressWarnings("unchecked")
    private List<String> drawnPointStyles() {
        return (List<String>) page.evaluate("() => { const plot = window.healthPlot;"
                + " return plot.series.slice(1).map((series, i) => { const points = series.points;"
                + "   return `${series.label} stroke=${points.stroke(plot, i + 1)} fill=${points.fill(plot, i + 1)}"
                + " size=${points.size} width=${points.width}`; }); }");
    }

    /** The point styles the classes take in the theme now applied. */
    private List<String> pointStylesOfTheTheme() {
        String muted = token("--pk-text-muted");
        String warning = token("--pk-warning-text");
        String danger = token("--pk-danger");
        return List.of(
                "Healthy stroke=" + muted + " fill=" + muted + " size=5 width=1",
                "Slow stroke=" + warning + " fill=" + warning + " size=8 width=1",
                "Problem stroke=" + danger + " fill=" + danger + " size=8 width=1",
                "Timed out stroke=" + danger + " fill=transparent size=10 width=2");
    }

    /** Charts the calls {@code calls} evaluates to at {@code thresholdMs} and checks the line is strictly inside the plot. */
    private void assertThresholdLineInsideThePlot(String calls, int thresholdMs) {
        List<?> readback = (List<?>) importModule(
                "dashboard/tabs/health-chart.js",
                "(async () => {"
                        + " const calls = " + calls + ";"
                        + " const mount = document.createElement('div');"
                        + " mount.style.width = '600px';"
                        + " document.body.append(mount);"
                        + " await m.createHealthChart(mount, {dateOptions: () => ({locale: 'en-US'}), onSelect() {}})"
                        + "   .setCalls(calls, arg, Date.now());"
                        + " await new Promise(resolve => setTimeout(resolve));"
                        + " return [calls.length, Number(mount.dataset.thresholdY), mount.querySelector('.u-over').clientHeight];"
                        + "})()",
                thresholdMs);

        assertThat(((Number) readback.get(0)).intValue()).isPositive();
        assertThat(((Number) readback.get(1)).doubleValue())
                .isStrictlyBetween(0.0, ((Number) readback.get(2)).doubleValue());
    }

    /** The class the chart gives an API call at {@code thresholdMs}, by the spec's order. */
    private static String classAt(JsonNode call, long thresholdMs) {
        if (call.path("timedOut").asBoolean()) {
            return "timed-out";
        }
        if (!"UP".equals(call.path("status").asText())) {
            return "problem";
        }
        return call.path("durationMs").asLong() >= thresholdMs ? "slow" : "healthy";
    }

    /** The chart's readback: each call's class and its point's position in CSS px inside {@code .u-over}. */
    private Map<Long, Mark> marks() {
        Map<Long, Mark> marks = new HashMap<>();
        for (String mark : page.getAttribute(CHART, "data-marks").split(" ", -1)) {
            String[] parts = mark.split(":", -1);
            marks.put(
                    Long.valueOf(parts[0]),
                    new Mark(parts[1], Double.parseDouble(parts[2]), Double.parseDouble(parts[3])));
        }
        return marks;
    }

    private void awaitMarkClass(long id, String callClass) {
        page.waitForFunction(
                "prefix => document.querySelector('" + CHART + "').dataset.marks.split(' ')"
                        + ".some(mark => mark.startsWith(prefix))",
                id + ":" + callClass + ":");
    }

    private double thresholdY() {
        return Double.parseDouble(page.getAttribute(CHART, "data-threshold-y"));
    }

    private String token(String name) {
        return (String)
                page.evaluate("name => getComputedStyle(document.documentElement).getPropertyValue(name).trim()", name);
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

    /** tabCheck's duration among the slow checks a row names, in seconds; a real check may be slow beside it. */
    private double slowCheckSeconds(Locator call) {
        String text = cell(call, "Slow checks").textContent();
        Matcher slowCheck = SLOW_CHECK.matcher(text);
        assertThat(slowCheck.find()).as("slow checks '%s'", text).isTrue();
        return Double.parseDouble(slowCheck.group(1));
    }

    /** The names of the slow checks a row lists as {@code <name> <duration>, ...}. */
    private List<String> slowCheckNames(Locator call) {
        String text = cell(call, "Slow checks").textContent();
        return text.isEmpty()
                ? List.of()
                : Arrays.stream(text.split(", ", -1))
                        .map(check -> check.substring(0, check.lastIndexOf(' ')))
                        .toList();
    }

    /** Every call of the history as the API serves it, by id. */
    private Map<Long, JsonNode> historyById() throws IOException, InterruptedException {
        Map<Long, JsonNode> calls = new HashMap<>();
        try (HttpClient client = HttpClient.newHttpClient()) {
            readJson(get(client, HEALTH + "/history?limit=10000"))
                    .path("calls")
                    .forEach(call -> calls.put(call.path("id").asLong(), call));
        }
        return calls;
    }

    /** The ids of the calls that took at least {@code thresholdMs}, newest first. */
    private List<Long> callIdsAtOrOver(long thresholdMs) throws IOException, InterruptedException {
        return historyById().values().stream()
                .filter(call -> call.path("durationMs").asLong() >= thresholdMs)
                .map(call -> call.path("id").asLong())
                .sorted(Comparator.reverseOrder())
                .toList();
    }

    /** The checks of an API call that took at least {@code thresholdMs}. */
    private static List<String> checksAtOrOver(JsonNode call, long thresholdMs) {
        List<String> slow = new ArrayList<>();
        call.path("checks").forEach(check -> {
            if (check.path("durationMs").isNumber() && check.path("durationMs").asLong() >= thresholdMs) {
                slow.add(check.path("name").asText());
            }
        });
        return slow;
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

    private record Mark(String callClass, double x, double y) {}

    /** The canvas around a point: {@code centre} is its pixel as r, g, b, a and {@code counts} the inked pixels by "r,g,b,a". */
    private record Paint(List<Integer> centre, Map<?, ?> counts) {

        boolean centreIsNear(List<Integer> rgb) {
            return near(centre, rgb);
        }

        /** How many inked pixels are of the colour {@code rgb}. */
        int pixelsNear(List<Integer> rgb) {
            return counts.entrySet().stream()
                    .filter(entry -> near(
                            Arrays.stream(((String) entry.getKey()).split(","))
                                    .map(Integer::valueOf)
                                    .toList(),
                            rgb))
                    .mapToInt(entry -> ((Number) entry.getValue()).intValue())
                    .sum();
        }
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
