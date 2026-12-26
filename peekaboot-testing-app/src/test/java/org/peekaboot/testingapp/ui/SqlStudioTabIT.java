package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.testingapp.ui.SqlStudioPage.CARD;
import static org.peekaboot.testingapp.ui.SqlStudioPage.CARD_TOGGLE;
import static org.peekaboot.testingapp.ui.SqlStudioPage.CELLS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.COMMIT;
import static org.peekaboot.testingapp.ui.SqlStudioPage.EDITOR;
import static org.peekaboot.testingapp.ui.SqlStudioPage.ENDLESS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.EXPLAIN;
import static org.peekaboot.testingapp.ui.SqlStudioPage.FAILURE;
import static org.peekaboot.testingapp.ui.SqlStudioPage.FORMAT;
import static org.peekaboot.testingapp.ui.SqlStudioPage.HISTORY;
import static org.peekaboot.testingapp.ui.SqlStudioPage.HISTORY_ENTRIES;
import static org.peekaboot.testingapp.ui.SqlStudioPage.INVENTORY;
import static org.peekaboot.testingapp.ui.SqlStudioPage.NOTE;
import static org.peekaboot.testingapp.ui.SqlStudioPage.ORDERS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.POOL;
import static org.peekaboot.testingapp.ui.SqlStudioPage.RAW_PLAN;
import static org.peekaboot.testingapp.ui.SqlStudioPage.REPLACE_WARNING;
import static org.peekaboot.testingapp.ui.SqlStudioPage.RESULT;
import static org.peekaboot.testingapp.ui.SqlStudioPage.RUN;
import static org.peekaboot.testingapp.ui.SqlStudioPage.SOURCE;
import static org.peekaboot.testingapp.ui.SqlStudioPage.STATUS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.STEPS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.SUMMARY;
import static org.peekaboot.testingapp.ui.SqlStudioPage.TIMINGS;

import com.deque.html.axecore.playwright.AxeBuilder;
import com.deque.html.axecore.results.CheckedNode;
import com.deque.html.axecore.results.Rule;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.ColorScheme;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The SQL Studio tab on the testing app's two data sources. Nothing here commits, since the databases are shared with
 * every class of this context, and no other class of it may run a statement: a data source takes one at a time.
 */
class SqlStudioTabIT extends PlaywrightTestBase {

    private static final String DATA_SOURCES = "**/peekaboot/api/sql-studio/data-sources";
    private static final String NOT_KEPT =
            "Your changes were not kept. Tick \"Commit changes\" and run it again to keep them.";
    private static final String RUN_ROUTE = "**/peekaboot/api/sql-studio/run";
    private static final String EXPLAIN_ROUTE = "**/peekaboot/api/sql-studio/explain";

    private SqlStudioPage studio;

    @BeforeEach
    void bindStudio() {
        studio = new SqlStudioPage(page);
    }

    private void openStudio() {
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
    }

    // --- Data source ---------------------------------------------------------------------

    @Test
    void theTabIsHiddenWhenItsFeatureIsOff() {
        serveJsonRewrittenBy("**/peekaboot/api/features", features -> features.put("sqlStudio", false));

        openDashboard();

        assertThat(dashboard.visibleTabs()).contains("meters").doesNotContain("sql-studio");
    }

    @Test
    void theCardFollowsTheSelectedDataSourceAndShowsWhatTheOverviewShows() {
        openDashboard();
        dashboard.openTab("sql-studio");
        assertThat(page.locator(SOURCE + " option").allTextContents()).containsExactlyInAnyOrder(ORDERS, INVENTORY);

        for (String name : List.of(ORDERS, INVENTORY)) {
            studio.selectSource(name);

            String card = " [data-datasource='" + name + "']";
            assertThat(page.locator(CARD + " .pk-card").count()).isOne();
            assertThat(page.locator(CARD + card + " .pk-kv").allTextContents())
                    .hasSizeGreaterThan(5)
                    .isEqualTo(
                            page.locator("#datasource-cards" + card + " .pk-kv").allTextContents());
        }
        assertThat((List<?>) page.evaluate("() => [...document.querySelectorAll('[id]')].map(e => e.id)"))
                .doesNotHaveDuplicates();
    }

    @Test
    void theOnlyDataSourceNeedsNoSelection() {
        serveSources(sources -> sources.withArray("dataSources").remove(0));

        openStudio();

        assertThat(page.isVisible(SOURCE)).isFalse();
        assertThat(page.locator(CARD + " .pk-card .pk-kv").count()).isGreaterThan(5);
    }

    /** The Overview shows the same card open. */
    @Test
    void theCardOpensOnRequestAndStaysAsTheReaderLeftIt() {
        openStudio();
        studio.selectSource(ORDERS);
        Locator toggle = page.locator(CARD_TOGGLE);

        assertThat(page.textContent(CARD + " .pk-card__header")).contains(ORDERS, "UP");
        assertThat(toggle.getAttribute("aria-expanded")).isEqualTo("false");
        assertThat(page.isVisible(CARD + " .pk-kv")).isFalse();

        toggle.focus();
        page.keyboard().press("Enter");
        assertThat(toggle.getAttribute("aria-expanded")).isEqualTo("true");
        assertThat(page.isVisible(CARD + " .pk-kv")).isTrue();
        refreshLeavingFocusInPlace(DATA_SOURCES);
        assertThat(page.isVisible(CARD + " .pk-kv")).isTrue();
        studio.selectSource(INVENTORY);
        assertThat(page.textContent(CARD + " .pk-card__header")).contains(INVENTORY);
        assertThat(page.isVisible(CARD + " .pk-kv")).isTrue();

        toggle.click();
        refreshLeavingFocusInPlace(DATA_SOURCES);
        assertThat(page.isVisible(CARD + " .pk-kv")).isFalse();
        studio.selectSource(ORDERS);
        assertThat(page.isVisible(CARD + " .pk-kv")).isFalse();
    }

    @Test
    void theOverviewsCardStaysOpen() {
        openDashboard();

        assertThat(page.isVisible("#datasource-cards .pk-kv")).isTrue();
        assertThat(page.locator("#datasource-cards .pk-card__header button").count())
                .isZero();
    }

    @ParameterizedTest
    @CsvSource({"1280, 800", "375, 812"})
    void thePoolNumbersTakeLittleRoom(int width, int height) {
        page.setViewportSize(width, height);
        openStudio();
        Locator tiles = page.locator(POOL + " .pk-insight-tile");

        assertThat(page.locator(POOL + " .pk-insight-tile__label").allTextContents())
                .containsExactly("Idle", "Active", "Waiting", "Max", "Pool auto-commit");
        assertThat(tiles.all())
                .extracting(tile -> tile.boundingBox().height)
                .allSatisfy(tall -> assertThat(tall).isLessThanOrEqualTo(30));
        assertThat(tiles.nth(1).boundingBox().width).as("as wide as its text").isLessThan(120);
        assertThat(studio.pageOverflow()).isZero();
        if (width == 1280) {
            Locator editor = page.locator(EDITOR);
            assertThat(editor.boundingBox().y + editor.boundingBox().height)
                    .as("the editor is in the window")
                    .isLessThan(height);
        }
    }

    @Test
    void openConnectionParamsSurviveARefresh() {
        openStudio();
        page.click(CARD_TOGGLE);
        page.click(CARD + " .pk-datasources__toggle button");

        refreshLeavingFocusInPlace(DATA_SOURCES);

        assertThat(page.isVisible(CARD + " .pk-datasources__params")).isTrue();
    }

    @Test
    void aDataSourceWithoutConnectionDetailsStillRunsAStatement() {
        serveInsightsRewrittenBy(insights -> insights.withArray("dataSources").removeAll());
        openStudio();
        studio.selectSource(ORDERS);

        assertThat(page.textContent(CARD)).contains(ORDERS).contains("No connection details yet");

        studio.run("select 42 as answer");
        assertThat(studio.cells()).containsExactly("42");
    }

    /** Another data source in its place would run the statement on the wrong database. */
    @Test
    void aSelectedDataSourceThatGoesAwayStaysSelected() {
        openStudio();
        studio.selectSource(INVENTORY);
        serveSources(sources -> sources.withArray("dataSources")
                .removeIf(source -> INVENTORY.equals(source.path("name").asString())));

        refreshLeavingFocusInPlace(DATA_SOURCES);

        assertThat(page.inputValue(SOURCE)).isEqualTo(INVENTORY);
        assertThat(page.locator(SOURCE + " option:checked").textContent()).isEqualTo(INVENTORY + " (no longer there)");
        assertThat(page.textContent(POOL)).contains("Not available");
    }

    @Test
    void theWarningIsAlwaysThere() {
        openStudio();

        assertThat(page.textContent("#sql-studio-tab .pk-callout--warning"))
                .isEqualTo("Statements run on the application's own connection pool and use its CPU and memory."
                        + " Not intended for serious debugging.");
    }

    @ParameterizedTest
    @ValueSource(ints = {1280, 375})
    void theTabSaysBeforeARunThatChangesAreRolledBack(int width) {
        page.setViewportSize(width, 812);
        openStudio();
        String unlessTicked = "Each statement runs in its own transaction, whatever the pool's auto-commit setting."
                + " Unless \"Commit changes\" is ticked, it is rolled back after the run.";

        Locator text = page.getByText(unlessTicked, new Page.GetByTextOptions().setExact(true));
        assertThat(text.isVisible()).isTrue();
        for (Locator described :
                List.of(page.locator(COMMIT), page.locator(POOL + " .pk-insight-tile:has-text('Pool auto-commit')"))) {
            assertThat(described.evaluate(
                            "it => document.getElementById(it.getAttribute('aria-describedby'))?.textContent"))
                    .isEqualTo(unlessTicked);
        }
        assertThat(studio.pageOverflow()).isZero();

        page.check(COMMIT);
        assertThat(text.isVisible()).isTrue();
    }

    @Test
    void aPoolOtherThanHikariHasNoNumbers() {
        serveSources(
                sources -> sources.withArray("dataSources").forEach(source -> ((ObjectNode) source).putNull("pool")));

        openStudio();

        assertThat(page.textContent(POOL)).isEqualTo("Connection poolNot available");
    }

    @Test
    void failedPoolNumbersLeaveTheRestAlone() {
        openStudio();
        studio.run("select 42 as answer");
        page.route(DATA_SOURCES, Route::abort);

        page.click("#refresh-btn");

        page.waitForSelector(POOL + ":has-text('Pool numbers unavailable')");
        assertThat(studio.cells()).containsExactly("42");
        studio.awaitRunnable();
    }

    // --- Running -------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"Control+Enter", "Meta+Enter"})
    void theKeysRunTheStatementAndTheEditorKeepsTheFocus(String keys) {
        openStudio();
        page.fill(EDITOR, "select 42 as \"theAnswer\"");
        page.press(EDITOR, keys);
        page.waitForSelector(SUMMARY);

        assertThat(page.textContent(RESULT + " .pk-sql-column__name")).isEqualTo("theAnswer");
        assertThat(page.textContent(RESULT + " .pk-sql-column__type")).isEqualTo("INTEGER");
        assertThat(studio.cells()).containsExactly("42");
        assertThat(page.textContent(STATUS)).startsWith("1 row, ");
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
    }

    @Test
    void anEmptyEditorOffersNothingToRun() {
        openStudio();
        page.fill(EDITOR, "  \n ");

        for (String action : List.of(RUN, EXPLAIN, FORMAT)) {
            assertThat(page.isDisabled(action)).as(action).isTrue();
        }
    }

    @Test
    void aChangeShowsItsCountAndThatItWasRolledBack() {
        openStudio();
        studio.selectSource(INVENTORY);

        studio.run("update stock set quantity = quantity");

        assertThat(page.textContent(SUMMARY)).containsPattern("^\\d+ rows? changedRolled back");
        assertThat(page.textContent(RESULT)).endsWith(NOT_KEPT);
        assertThat(page.textContent(STATUS)).contains("Rolled back").endsWith(NOT_KEPT);
        assertThat(page.locator(RESULT + " table").count()).isZero();
    }

    /** As PostgreSQL undoes a new table. */
    @Test
    void ddlThatWasRolledBackSaysThatItWasNotKept() {
        serveJsonRewrittenBy(
                RUN_ROUTE, answer -> answer.put("outcome", "ROLLED_BACK").put("updateCount", -1));
        openStudio();

        studio.run("select 1");

        assertThat(page.textContent(SUMMARY)).startsWith("DoneRolled back");
        assertThat(page.textContent(RESULT)).contains(NOT_KEPT);
    }

    /** PostgreSQL answers with rows for a change that returns some. */
    @Test
    void aChangeThatReturnsRowsSaysThatItWasNotKept() {
        serveJsonRewrittenBy(RUN_ROUTE, answer -> answer.put("outcome", "ROLLED_BACK"));
        openStudio();

        studio.run("select 1");

        assertThat(page.textContent(RESULT)).contains(NOT_KEPT);
    }

    @ParameterizedTest
    @CsvSource({
        "select id from stock, false, ''",
        "update stock set quantity = quantity where 1 = 0, false, Rolled back",
        "update stock set quantity = quantity, true, Committed"
    })
    void whatChangedNothingOrWasCommittedSaysNothingOfLostChanges(String sql, boolean commit, String badge) {
        openStudio();
        studio.selectSource(INVENTORY);
        page.setChecked(COMMIT, commit);

        studio.run(sql);

        assertThat(String.join("", page.locator(SUMMARY + " .pk-badge").allTextContents()))
                .isEqualTo(badge);
        assertThat(page.textContent(RESULT)).doesNotContain("not kept");
        assertThat(page.textContent(STATUS)).isNotEmpty().doesNotContain("not kept");
    }

    /** Each on a ground of its own, and none on the one of an error. */
    @Test
    void theBadgesOfTheOutcomesLookDifferent() {
        String[] outcome = new String[1];
        serveJsonRewrittenBy(RUN_ROUTE, answer -> answer.put("outcome", outcome[0]));
        openStudio();
        Set<Object> grounds = new HashSet<>(List.of(badgeGround("error"), badgeGround("muted")));

        for (String next : List.of("ROLLED_BACK", "NOT_ROLLED_BACK", "COMMITTED")) {
            outcome[0] = next;
            studio.awaitRunnable();
            studio.run("select 1");
            Object ground =
                    page.locator(SUMMARY + " .pk-badge").evaluate("badge => getComputedStyle(badge).backgroundColor");

            assertThat(ground).as(next).isNotEqualTo("rgba(0, 0, 0, 0)");
            assertThat(grounds.add(ground)).as(next).isTrue();
        }
    }

    /** What MySQL answers for a MyISAM table. */
    @Test
    void aChangeThatStayedSaysSoInTheWarningColour() {
        serveJsonRewrittenBy(RUN_ROUTE, answer -> answer.put("outcome", "NOT_ROLLED_BACK"));
        openStudio();
        studio.selectSource(INVENTORY);

        studio.run("update stock set quantity = quantity");

        String stayed = "The statement changed a table that does not take part in transactions, such as a MyISAM table."
                + " That change stayed.";
        assertThat(page.textContent(SUMMARY)).containsPattern("^\\d+ rows? changedNot rolled back");
        assertThat(page.locator(SUMMARY + " .pk-badge--warn").textContent()).isEqualTo("Not rolled back");
        assertThat(page.textContent(RESULT)).endsWith(stayed);
        assertThat(page.textContent(STATUS)).contains("Not rolled back").endsWith(stayed);
        assertNoViolations("not rolled back");
    }

    @Test
    void aSyntaxErrorShowsTheDriversMessageAndCodesAndLeavesTheFocus() {
        openStudio();
        page.fill(EDITOR, "select * frm person");
        page.press(EDITOR, "Control+Enter");
        page.waitForSelector(FAILURE);

        assertThat(page.textContent(FAILURE + " .pk-sql-failure__detail")).contains("Syntax error in SQL statement");
        assertThat(page.textContent(FAILURE + " .pk-sql-failure__codes"))
                .matches("SQLSTATE 42\\w{3}, vendor code \\d+");
        assertThat(page.textContent(STATUS)).contains("Syntax error in SQL statement");
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
    }

    @Test
    void cancelEndsARunningStatement() {
        openStudio();
        studio.start(ENDLESS);
        for (String control : List.of(SOURCE, EXPLAIN, COMMIT)) {
            assertThat(page.isDisabled(control)).as(control).isTrue();
        }

        page.click(RUN);
        studio.awaitIdle();

        assertThat(page.textContent(FAILURE)).contains("cancelled");
        assertThat(page.isEnabled(SOURCE)).isTrue();
    }

    @Test
    void aCancelThatFailsSaysSoUntilTheStatementEnds() {
        openStudio();
        loseFirst("**/peekaboot/api/sql-studio/cancel");
        studio.start(ENDLESS);

        page.click(RUN);
        page.waitForSelector(NOTE + ":has-text('Cancel failed')");
        page.click(RUN);
        studio.awaitIdle();

        assertThat(page.textContent(NOTE)).isEmpty();
    }

    /** The second click of a double click would land on Cancel. */
    @Test
    void aSecondRunWhileOneIsAtWorkIsDropped() {
        // tall enough that showing the result scrolls nothing, so both clicks land on the button
        page.setViewportSize(1280, 1600);
        openStudio();
        List<String> posts = studio.recordPosts();
        ParkedRequest answer = parkFirst(RUN_ROUTE);
        page.fill(EDITOR, "select 42 as answer");

        page.dblclick(RUN);
        page.press(EDITOR, "Control+Enter");
        answer.awaitParked();
        // a request of its own, so any the page sent before it has been seen
        refreshLeavingFocusInPlace(DATA_SOURCES);
        assertThat(posts).containsExactly("run");

        answer.resume();
        studio.awaitIdle();
        assertThat(studio.cells()).containsExactly("42");
    }

    /** Whether a request without an answer reached the server is anybody's guess; what was asked of it is not. */
    @Test
    void aLostAnswerSaysWhatMayHaveHappened() {
        openStudio();
        loseFirst(RUN_ROUTE);
        studio.run("update person set email = email");
        assertThat(page.textContent(FAILURE))
                .endsWith("The statement may have run. SQL Studio does not commit its changes.");
        assertThat(page.textContent(STATUS)).endsWith("SQL Studio does not commit its changes.");

        // never reaches the server either
        loseFirst(RUN_ROUTE);
        page.check(COMMIT);
        studio.run("update person set email = email");
        assertThat(page.textContent(FAILURE)).endsWith("It may have taken effect all the same.");
    }

    @Test
    void aLostAnswerToRealTimingsSaysThatNothingIsCommitted() {
        serveSources(sources ->
                sources.withArray("dataSources").forEach(source -> ((ObjectNode) source).put("timings", true)));
        openStudio();
        loseFirst(EXPLAIN_ROUTE);
        page.fill(EDITOR, "select 1");

        page.click(TIMINGS);
        studio.awaitIdle();

        assertThat(page.textContent(FAILURE)).endsWith("SQL Studio does not commit its changes.");
    }

    /** The focus moves from Explain to Cancel, where the key is still down. */
    @Test
    void aHeldEnterOnExplainDoesNotCancelIt() {
        openStudio();
        List<String> posts = studio.recordPosts();
        ParkedRequest answer = parkFirst(EXPLAIN_ROUTE);
        page.fill(EDITOR, "select 1");

        page.focus(EXPLAIN);
        page.keyboard().down("Enter");
        answer.awaitParked();
        assertThat(studio.focusedId()).isEqualTo("sql-studio-run");
        page.keyboard().down("Enter");
        page.keyboard().up("Enter");
        refreshLeavingFocusInPlace(DATA_SOURCES);

        assertThat(posts).containsExactly("explain");
        answer.resume();
        studio.awaitIdle();
    }

    /** The server says so as well for a statement it has not begun, which can still be cancelled a moment later. */
    @Test
    void aCancelTheServerTurnsDownAsksToTryAgain() {
        openStudio();
        studio.start(ENDLESS);
        Runnable release = interceptUntilReleased(
                "**/peekaboot/api/sql-studio/cancel",
                route -> route.fulfill(new Route.FulfillOptions()
                        .setContentType("application/json")
                        .setBody("{\"cancelled\": false}")));

        page.click(RUN);
        page.waitForSelector(NOTE + ":has-text('could not be cancelled')");
        assertThat(page.textContent(NOTE)).contains("may be starting").endsWith("Try again.");

        release.run();
        page.click(RUN);
        studio.awaitIdle();
    }

    @Test
    void aRefreshTouchesNeitherEditorNorResult() {
        openStudio();
        studio.run("select 42 as answer");
        page.evaluate("selector => { window.shownCell = document.querySelector(selector); }", CELLS);
        page.fill(EDITOR, "select 43");

        refreshLeavingFocusInPlace(DATA_SOURCES);

        assertThat(page.evaluate("selector => window.shownCell === document.querySelector(selector)", CELLS))
                .isEqualTo(true);
        assertThat(page.inputValue(EDITOR)).isEqualTo("select 43");
    }

    @Test
    void aRefreshDuringARunLeavesItRunning() {
        openStudio();
        ParkedRequest answer = parkFirst(RUN_ROUTE);
        studio.start("select 42 as answer");
        answer.awaitParked();

        refreshLeavingFocusInPlace(DATA_SOURCES);
        assertThat(page.textContent(RUN)).isEqualTo("Cancel");
        assertThat(page.textContent(RESULT)).startsWith("Running on");
        assertThat(page.inputValue(EDITOR)).isEqualTo("select 42 as answer");

        answer.resume();
        studio.awaitIdle();
        assertThat(studio.cells()).containsExactly("42");
    }

    // --- Result --------------------------------------------------------------------------

    @Test
    void rowsComeInPagesOfFifty() {
        openStudio();
        studio.run("select x from system_range(1, 120)");
        assertThat(page.textContent(RESULT + " .pk-pager__readout")).isEqualTo("Page 1 of 3");

        page.click(RESULT + " button:text-is('Next')");
        page.click(RESULT + " button:text-is('Next')");

        assertThat(page.textContent(RESULT + " .pk-pager__readout")).isEqualTo("Page 3 of 3");
        assertThat(studio.cells()).hasSize(20).startsWith("101").endsWith("120");
        // Next went dead under the pointer
        assertThat(page.evaluate("() => document.activeElement.textContent")).isEqualTo("Previous");
    }

    @Test
    void countAllReplacesTheOpenCountWithTheTotal() {
        openStudio();
        studio.run("select x from system_range(1, 1200)");
        assertThat(page.textContent(SUMMARY)).startsWith("1,000+ rows, showing the first 1,000");
        page.fill(EDITOR, "select 'typed meanwhile'");

        page.click(SUMMARY + " button:text-is('Count all')");
        page.waitForSelector(SUMMARY + ":has-text('1,200 rows')");
        studio.awaitIdle();

        assertThat(page.textContent(SUMMARY))
                .startsWith("1,200 rows, showing the first 1,000")
                .doesNotContain("Count all");
        assertThat(page.textContent(STATUS)).startsWith("1,200 rows");
        assertThat((String) page.evaluate("() => document.activeElement.textContent"))
                .startsWith("Copy 1,000 rows as CSV");
    }

    @Test
    void aFailedCountLeavesTheRowsStanding() {
        openStudio();
        studio.run("select x from system_range(1, 1200)");
        loseFirst("**/peekaboot/api/sql-studio/count");

        page.click(SUMMARY + " button:text-is('Count all')");
        page.waitForSelector(FAILURE);

        assertThat(studio.cells()).hasSize(50);
        assertThat(page.isVisible(SUMMARY + " button:text-is('Count all')")).isTrue();
    }

    @Test
    void nullAnEmptyTextAndTheTextNullAreToldApart() {
        openStudio();
        studio.run("select cast(null as varchar), '', 'NULL', x'cafe', ' a'");

        assertThat(studio.cells()).containsExactly("NULL", "empty", "NULL", "binary, 2.00 B", " a");
        assertThat(page.locator(CELLS + " .pk-note").allTextContents())
                .containsExactly("NULL", "empty", "binary, 2.00 B");
    }

    @Test
    void columnsWithOneLabelKeepBothValues() {
        openStudio();
        studio.run("select 1 as a, 2 as a");

        assertThat(page.locator(RESULT + " .pk-sql-column__name").allTextContents())
                .containsExactly("A", "A");
        assertThat(studio.cells()).containsExactly("1", "2");
    }

    @Test
    void aLongTextOpensOnRequestAndSaysWhereItWasCut() {
        openStudio();
        studio.run("select repeat('ab ', 4000)");
        assertThat(studio.cells().getFirst()).hasSizeLessThan(250);

        page.click(CELLS + " button");

        assertThat(studio.cells().getFirst()).hasSizeGreaterThan(10_000).contains("cut after 10,000 characters");
    }

    // Reading the clipboard back needs the clipboard-read permission, which only Chromium has.
    @Tag("chromium-only")
    @Test
    void theRowsAreCopiedAsCsv() {
        page.context().grantPermissions(List.of("clipboard-read", "clipboard-write"));
        openStudio();
        studio.run(
                "select 'a,b' as x, 'say \"hi\"' as y, null as z union all select 'c', 'two' || char(10) || 'lines', 1");

        page.click(SUMMARY + " .pk-copy");
        page.waitForSelector(SUMMARY + " .pk-copy--copied");

        assertThat(page.evaluate("() => navigator.clipboard.readText()"))
                .isEqualTo("X,Y,Z\r\n\"a,b\",\"say \"\"hi\"\"\",\r\nc,\"two\nlines\",1");
    }

    @Test
    void aCutCellIsPointedOutBesideTheCopy() {
        openStudio();
        studio.run("select repeat('ab ', 4000)");
        assertThat(page.textContent(SUMMARY)).endsWith("Long texts are cut in the copy too.");

        studio.run("select repeat('ab ', 100)");
        assertThat(page.textContent(SUMMARY)).doesNotContain("cut");
    }

    /** What PostgreSQL answers to {@code select from person}. */
    @Test
    void rowsWithoutColumnsAreNoChange() {
        serveJsonRewrittenBy(RUN_ROUTE, answer -> {
            answer.withArray("columns").removeAll();
            answer.withArray("rows").forEach(row -> ((ArrayNode) row).removeAll());
        });
        openStudio();

        studio.run("select 1 union all select 2");

        assertThat(page.textContent(SUMMARY)).startsWith("2 rows").doesNotContain("changed", "Copy");
        assertThat(page.textContent(STATUS)).startsWith("2 rows, ");
    }

    // --- Explain, Format, History ---------------------------------------------------------

    @Test
    void explainShowsThePlan() {
        openStudio();
        studio.selectSource(ORDERS);
        page.fill(EDITOR, "select * from person where id = 1");
        page.click(EXPLAIN);
        studio.awaitIdle();

        assertThat(page.textContent(RAW_PLAN)).contains("PRIMARY_KEY");
        assertThat(page.locator(STEPS).count()).as("H2 has no tree").isZero();
        assertThat(page.textContent(SUMMARY)).isEqualTo("Not run, on dataSourceCopy raw plan⧉");
        assertThat(page.textContent(STATUS)).isEqualTo("The plan is ready");
        assertThat(page.isVisible(TIMINGS)).as("H2 has no real timings here").isFalse();
        assertThat(studio.focusedId()).isEqualTo("sql-studio-explain");
    }

    /** As for a data source whose pool is not HikariCP. */
    @Test
    void aDatabaseTheTabDoesNotKnowDecidesOnRealTimingsItself() {
        serveSources(sources -> sources.withArray("dataSources")
                .forEach(source -> ((ObjectNode) source).putNull("product").put("timings", true)));
        openStudio();

        studio.explain(TIMINGS, "select 1");

        assertThat(page.textContent(FAILURE)).isEqualTo("SQL Studio cannot read real timings from this database.");
    }

    @Test
    void aDatabaseThatExplainsNoChangesSaysSoInWords() {
        serveSources(sources -> sources.withArray("dataSources")
                .forEach(source -> ((ObjectNode) source)
                        .put("product", "MYSQL")
                        .put("explain", "TREE")
                        .put("timings", true)
                        .put("explainsChanges", false)));
        openStudio();
        assertThat(page.isVisible(TIMINGS)).isTrue();
        assertThat(page.isVisible("#sql-studio-timings-note")).isTrue();

        page.fill(EDITOR, "delete from person");
        assertThat(page.isDisabled(EXPLAIN)).isTrue();
        assertThat(page.isDisabled(TIMINGS)).isTrue();
        assertThat(page.textContent("#sql-studio-explain-note"))
                .isEqualTo("MySQL explains only SELECT here, because Explain runs read-only.");

        page.fill(EDITOR, "select 1");
        assertThat(page.isEnabled(EXPLAIN)).isTrue();
        assertThat(page.textContent("#sql-studio-explain-note")).isEmpty();
    }

    @Test
    void formatLaysOutTheStatementOrSaysThatItCannot() {
        openStudio();
        page.fill(EDITOR, "select id, email from person where id = 1 and email is not null");
        page.click(FORMAT);
        page.waitForFunction("selector => document.querySelector(selector).value.includes('\\n')", EDITOR);
        assertThat(page.textContent(STATUS)).isEqualTo("The statement is formatted");

        String commented = "delete from person -- where id = 1 and email is null";
        page.fill(EDITOR, commented);
        page.click(FORMAT);
        page.waitForSelector(NOTE + ":has-text('cannot be formatted')");
        assertThat(page.inputValue(EDITOR)).isEqualTo(commented);
    }

    @Test
    void whatIsTypedWhileFormatIsAtWorkWins() {
        openStudio();
        ParkedRequest answer = parkFirst("**/peekaboot/api/sql-studio/format");
        page.fill(EDITOR, "select 1");
        page.click(FORMAT);
        answer.awaitParked();
        page.fill(EDITOR, "select 2");

        page.waitForResponse("**/peekaboot/api/sql-studio/format", answer::resume)
                .finished();
        page.evaluate("() => new Promise(resolve => setTimeout(resolve))");

        assertThat(page.inputValue(EDITOR)).isEqualTo("select 2");
    }

    @Test
    void formatIsHiddenWithoutAFormatter() {
        serveSources(sources -> sources.put("formatter", false));

        openStudio();

        assertThat(page.isVisible(FORMAT)).isFalse();
    }

    @Test
    void historyBringsAStatementBackAlsoAfterAReload() {
        openStudio();
        studio.run("select 1");
        studio.run("select\n  2");
        page.reload();
        page.waitForSelector(Dashboard.tabReadySelector("sql-studio"));

        page.click(HISTORY);
        assertThat(page.locator(HISTORY_ENTRIES).allTextContents()).containsExactly("select 2", "select 1");
        page.locator(HISTORY_ENTRIES).first().click();

        assertThat(page.inputValue(EDITOR)).isEqualTo("select\n  2");
        assertThat(page.locator(HISTORY_ENTRIES).first().isVisible()).isFalse();
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
    }

    /** The backtick quotes a name on MySQL alone, so the server has to know where the statement would run. */
    @Test
    void formatNamesTheDataSource() {
        openStudio();
        studio.selectSource(INVENTORY);
        page.fill(EDITOR, "select 1");

        Request request = page.waitForRequest("**/peekaboot/api/sql-studio/format", () -> page.click(FORMAT));

        assertThat(readJson(request.postData()).path("dataSource").asString()).isEqualTo(INVENTORY);
    }

    @Test
    void aStatementFromTheHistoryDoesNotTakeOverTheTick() {
        openStudio();
        studio.run("select 1");
        page.check(COMMIT);

        page.click(HISTORY);
        page.locator(HISTORY_ENTRIES).first().click();

        assertThat(page.isChecked(COMMIT)).isFalse();
    }

    @Test
    void aStatementFromElsewhereDuringAnExplainDoesNotTakeOverTheTick() {
        openStudio();
        // the tab's own instance goes with its elements, and the test holds the one that takes them over
        importModuleIntoOpenPage("dashboard/tabs/sql-studio.js", """
                (async () => {
                    const {createClient} = await load('shared/api.js');
                    const panel = document.getElementById('sql-studio-tab');
                    const copy = panel.cloneNode(true);
                    panel.replaceWith(copy);
                    window.studioTab = m.create(copy);
                    await window.studioTab.show({}, {client: createClient({basePath: '/peekaboot'}), locale: 'en-US'});
                })()""", null);
        ParkedRequest answer = parkFirst(EXPLAIN_ROUTE);
        page.fill(EDITOR, "select 1");
        page.check(COMMIT);
        page.click(EXPLAIN);
        answer.awaitParked();

        page.evaluate("() => window.studioTab.openStatement({sql: 'delete from person'})");
        answer.resume();
        studio.awaitIdle();

        assertThat(page.inputValue(EDITOR)).isEqualTo("delete from person");
        assertThat(page.isChecked(COMMIT)).isFalse();
    }

    /** The way in for a statement from a trace: before the data sources are known, and with one that is unknown. */
    @Test
    void aStatementFromElsewhereFillsTheEditorAndRunsNothing() {
        openDashboard();
        List<String> posts = studio.recordPosts();
        importModuleIntoOpenPage("dashboard/tabs/sql-studio.js", """
                (async () => {
                    const {createClient} = await load('shared/api.js');
                    const tab = m.create(document.getElementById('sql-studio-tab'));
                    document.getElementById('sql-studio-commit').checked = true;
                    tab.openStatement({sql: 'select 1', dataSource: arg, note: 'From a trace'});
                    await tab.show({}, {client: createClient({basePath: '/peekaboot'}), locale: 'en-US'});
                    tab.openStatement({sql: 'select 2', dataSource: 'gone', note: 'From another trace'});
                })()""", ORDERS);

        assertThat(page.inputValue(EDITOR)).isEqualTo("select 2");
        assertThat(page.textContent(NOTE)).isEqualTo("From another trace");
        assertThat(page.inputValue(SOURCE)).isEqualTo(ORDERS);
        assertThat(page.isChecked(COMMIT)).isFalse();
        assertThat(posts).isEmpty();
    }

    // --- Looks and access ----------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(
            value = ColorScheme.class,
            names = {"LIGHT", "DARK"})
    void everyStateOfTheTabIsAccessible(ColorScheme scheme) {
        emulateOsColorScheme(scheme);
        openDashboard();
        dashboard.openTab("sql-studio");

        studio.run("select x, cast(null as varchar) as n, repeat('ab ', 4000) as t from system_range(1, 1200)");
        page.click(HISTORY);
        assertNoViolations("a result with the history open");
        page.click(CARD_TOGGLE);
        assertNoViolations("the data source's details open");
        studio.run("select * frm person");
        assertNoViolations("an error");
        page.fill(EDITOR, "select 1");
        page.click(EXPLAIN);
        studio.awaitIdle();
        assertNoViolations("a plan");
        studio.selectSource(INVENTORY);
        studio.awaitRunnable();
        studio.run("update stock set quantity = quantity");
        assertNoViolations("a change that was rolled back");
        page.route(
                "**/peekaboot/api/traces/0123456789abcdef0123456789abcdef",
                route -> route.fulfill(new Route.FulfillOptions()
                        .setContentType("application/json")
                        .setBody("""
                        {"data": {"queries": [{"spanId": "query", "statement": {"text": "select 2", "parameters": []}}]}}""")));
        page.evaluate("() => { location.hash = '#sql-studio?trace=0123456789abcdef0123456789abcdef&span=query'; }");
        page.waitForSelector(REPLACE_WARNING);
        assertNoViolations("the warning before a query from a trace replaces the statement");
    }

    /** The card and the tiles push the result out of a laptop's window, where a run would seem to do nothing. */
    @Test
    void theAnswerIsInSightWithTheEditorAboveIt() {
        page.setViewportSize(1280, 720);
        openStudio();
        for (String sql : List.of("select x from system_range(1, 100)", "select * frm person")) {
            page.fill(EDITOR, sql);
            page.evaluate("() => window.scrollTo(0, 0)");
            page.press(EDITOR, "Control+Enter");
            page.waitForSelector(SUMMARY + ", " + FAILURE);
            studio.awaitIdle();

            assertThat(page.evaluate("""
                    ([editor, answer]) => document.querySelector(editor).getBoundingClientRect().top >= 0
                        && document.querySelector(answer).getBoundingClientRect().bottom <= window.innerHeight
                    """, List.of(EDITOR, SUMMARY + ", " + FAILURE)))
                    .as(sql)
                    .isEqualTo(true);
        }
    }

    @Test
    void aWideResultScrollsInItsOwnBoxOnAPhone() {
        page.setViewportSize(375, 812);
        openStudio();

        studio.run("select x, repeat('w', 300) as a, repeat('ab ', 60) as b, x as c, x as d from system_range(1, 60)");

        assertThat(studio.pageOverflow()).isZero();
        Locator box = page.locator(RESULT + " .pk-table-scroll");
        assertThat(box.evaluate("box => box.scrollWidth > box.clientWidth")).isEqualTo(true);
        // Chromium focuses a scroll box by itself, WebKit needs this
        assertThat(box.getAttribute("tabindex")).isEqualTo("0");
        box.focus();
        page.keyboard().press("ArrowRight");
        page.waitForFunction(
                "selector => document.querySelector(selector).scrollLeft > 0", RESULT + " .pk-table-scroll");
    }

    /** What the shared badge of this variant is painted on. */
    private Object badgeGround(String variant) {
        return page.evaluate("""
                variant => {
                    const badge = document.createElement('span');
                    badge.className = 'pk-badge pk-badge--' + variant;
                    document.body.append(badge);
                    const ground = getComputedStyle(badge).backgroundColor;
                    badge.remove();
                    return ground;
                }""", variant);
    }

    private void serveSources(Consumer<ObjectNode> rewrite) {
        serveJsonRewrittenBy(DATA_SOURCES, rewrite);
    }

    private void assertNoViolations(String state) {
        List<Rule> violations = new AxeBuilder(page)
                .include("#sql-studio-tab")
                .withTags(List.of("wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"))
                .analyze()
                .getViolations();
        assertThat(violations)
                .extracting(rule -> Map.of(
                        rule.getId(),
                        rule.getNodes().stream().map(CheckedNode::getHtml).toList()))
                .as(state)
                .isEmpty();
    }
}
