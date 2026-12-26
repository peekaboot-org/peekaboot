package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.testingapp.ui.SqlStudioPage.COMMIT;
import static org.peekaboot.testingapp.ui.SqlStudioPage.EDITOR;
import static org.peekaboot.testingapp.ui.SqlStudioPage.EXPLAIN;
import static org.peekaboot.testingapp.ui.SqlStudioPage.FORMAT;
import static org.peekaboot.testingapp.ui.SqlStudioPage.HISTORY;
import static org.peekaboot.testingapp.ui.SqlStudioPage.HISTORY_ENTRIES;
import static org.peekaboot.testingapp.ui.SqlStudioPage.INVENTORY;
import static org.peekaboot.testingapp.ui.SqlStudioPage.KEEP_MINE;
import static org.peekaboot.testingapp.ui.SqlStudioPage.NOTE;
import static org.peekaboot.testingapp.ui.SqlStudioPage.ORDERS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.REPLACE;
import static org.peekaboot.testingapp.ui.SqlStudioPage.REPLACE_WARNING;
import static org.peekaboot.testingapp.ui.SqlStudioPage.RESULT;
import static org.peekaboot.testingapp.ui.SqlStudioPage.RUN;
import static org.peekaboot.testingapp.ui.SqlStudioPage.SOURCE;
import static org.peekaboot.testingapp.ui.SqlStudioPage.TIMINGS;

import com.deque.html.axecore.playwright.AxeBuilder;
import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Mouse;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.ColorScheme;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.tags.DatabaseProductTag;
import org.peekaboot.backend.tracing.tags.QueryParameterTags;
import org.peekaboot.fixtures.PersonSearchFixtureController;
import org.peekaboot.testingapp.integration.TraceShapes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The way from a query of a trace to the SQL Studio tab. Nothing here runs a statement, since the
 * data sources are shared with every class of this context.
 */
class SqlStudioFromTraceIT extends TraceOverlayTestBase {

    private static final String LINK = ".pk-sql__actions a";

    private static final String SQL = "select * from person where name = ? and age > ? and token = ?";
    private static final String FILLED = "select * from person where name = 'O''Neil?' and age > (-3) and token = ?";
    private static final String PARAMETERS = "[[\"'O''Neil?'\",\"-3\",\"'******'\"]]";

    private SqlStudioPage studio;
    private List<String> posts;

    @BeforeEach
    void bindStudio() {
        studio = new SqlStudioPage(page);
        posts = studio.recordPosts();
    }

    // --- The link ------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"queries", "spans"})
    void aQueryOpensInTheStudioWithItsValuesAndRunsNothing(String tab) {
        String traceId = storedQuery("inventory-db");
        openQuery(traceId, tab);

        overlay.click(LINK);
        awaitOpened();

        assertThat(page.inputValue(EDITOR)).isEqualTo(FILLED);
        assertThat(page.textContent(NOTE))
                .isEqualTo("Opened from a trace. Nothing has run. 1 value is left to fill in, shown as ?.");
        assertThat(page.inputValue(SOURCE)).isEqualTo(INVENTORY);
        assertThat(page.isChecked(COMMIT)).isFalse();
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
        assertThat(page.isVisible("#peekaboot-trace-overlay")).isFalse();
        assertThat(posts).isEmpty();
    }

    /** With a real capture, in both ways to instrument JDBC. */
    @Test
    void aQueryTheApplicationRanOpensWithTheValueItRanWith() {
        String traceId = traceIdOf(page.navigate(baseUrl + "/api/person/4711"));
        awaitTrace(traceId, "trace => (trace.data.queries || []).length > 0");
        openQuery(traceId, "queries");

        overlay.click(LINK);
        awaitOpened();

        assertThat(page.inputValue(EDITOR)).contains("person").endsWith("=4711");
        assertThat(page.textContent(NOTE)).isEqualTo("Opened from a trace. Nothing has run.");
        assertThat(page.inputValue(SOURCE)).isEqualTo(ORDERS);
    }

    /** Spring Data writes {@code escape '\'} behind each LIKE. With a real capture, in both ways to instrument JDBC. */
    @Test
    void aSpringDataSearchOpensWithItsValues() {
        String traceId = traceIdOf(
                page.navigate(baseUrl + PersonSearchFixtureController.PATH + "?lastName=O'Neil&email=example"));
        awaitTrace(traceId, "trace => (trace.data.queries || []).length > 0");
        openQuery(traceId, "queries");

        overlay.click(LINK);
        awaitOpened();

        assertThat(page.inputValue(EDITOR))
                .contains(" like 'O''Neil%' escape '\\' ")
                .endsWith(" like '%example%' escape '\\'");
        assertThat(page.textContent(NOTE)).isEqualTo("Opened from a trace. Nothing has run.");
    }

    /** Connector/J can send the clock of the connection's zone, and the trace has the one of the JVM. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTimeIsLeftOpenWhereMySqlsDriverMaySendAnotherClock(boolean keepsJvmClock) {
        serveJsonRewrittenBy(
                "**/peekaboot/api/sql-studio/data-sources",
                answer -> answer.withArray("dataSources")
                        .forEach(source -> ((ObjectNode) source).put("keepsJvmClock", keepsJvmClock)));
        String traceId = stored(id -> List.of(
                TraceShapes.httpRoot(id, "/persons").at(0, 20).build(),
                TraceShapes.query(id, "query", "root", "mysql", "select * from person where born < ?")
                        .tag(DatabaseProductTag.KEY, "MYSQL")
                        .tag("jdbc.datasource.name", "orders-db")
                        .tag(QueryParameterTags.PARAMETERS_TAG, "[[\"'2026-12-24T10:00'\"]]")
                        .at(5, 2)
                        .build()));

        openLink(traceId, "query");
        awaitOpened();

        assertThat(page.inputValue(EDITOR))
                .isEqualTo("select * from person where born < " + (keepsJvmClock ? "'2026-12-24T10:00'" : "?"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"queries", "spans"})
    void aQueryHasNoLinkWithTheFeatureOff(String tab) {
        serveJsonRewrittenBy("**/peekaboot/api/features", features -> features.put("sqlStudio", false));

        openQuery(storedQuery("orders-db"), tab);

        assertThat(overlay.evaluate("root => root.querySelectorAll('" + LINK + "').length"))
                .isEqualTo(0);
    }

    @Test
    void theKeyboardFollowsTheLink() {
        openQuery(storedQuery("orders-db"), "queries");

        overlay.evaluate("root => root.querySelector('" + LINK + "').focus()");
        page.keyboard().press("Enter");
        awaitOpened();

        assertThat(page.inputValue(EDITOR)).isEqualTo(FILLED);
        assertThat(page.inputValue(SOURCE)).isEqualTo(ORDERS);
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
    }

    @Test
    void backReturnsToTheTrace() {
        String traceId = storedQuery("orders-db");
        openQuery(traceId, "queries");
        overlay.click(LINK);
        awaitOpened();

        page.goBack();

        overlay.awaitTrace(traceId);
        overlay.waitFor(LINK);
    }

    /** The page is the application's, so the dashboard opens beside it. */
    @Test
    void theOverlayOnAnApplicationPageOpensTheStudioInANewTab() {
        openPersonsPage();
        String applicationPage = page.url();
        awaitTrace(toolbar.traceId(), "trace => (trace.data.queries || []).length > 0");
        toolbar.openOverlay();
        overlay.openTab("queries");
        overlay.waitFor(LINK);
        assertThat(overlay.evaluate("root => root.querySelector('" + LINK + "').title"))
                .isEqualTo("Opens in a new tab");

        Page opened = page.context().waitForPage(() -> overlay.click(LINK));
        List<String> postsThere = new SqlStudioPage(opened).recordPosts();
        opened.waitForSelector(NOTE + ":text('Opened from a trace')");

        assertThat(opened.url()).endsWith("#sql-studio");
        assertThat(opened.inputValue(EDITOR)).containsIgnoringCase("select").containsIgnoringCase("person");
        assertThat(opened.inputValue(SOURCE)).isEqualTo(ORDERS);
        assertThat(postsThere).isEmpty();
        assertThat(page.url()).isEqualTo(applicationPage);
    }

    /** The bar carries the feature itself, since it never asks the endpoint. */
    @Test
    void theOverlayOnAnApplicationPageHasNoLinkWithTheFeatureOff() {
        page.route("**/persons", route -> {
            APIResponse response = route.fetch();
            route.fulfill(new Route.FulfillOptions()
                    .setResponse(response)
                    .setBody(response.text().replace("\"sqlStudio\":true", "\"sqlStudio\":false")));
        });
        openPersonsPage();
        awaitTrace(toolbar.traceId(), "trace => (trace.data.queries || []).length > 0");

        toolbar.openOverlay();
        overlay.openTab("queries");
        overlay.waitFor(".pk-sql__actions");

        assertThat(overlay.evaluate("root => root.querySelectorAll('" + LINK + "').length"))
                .isEqualTo(0);
    }

    // --- What travels --------------------------------------------------------------------

    /** Only ids are in the link, and the browser keeps neither the statement nor its values. */
    @Test
    void neitherTheLinkNorTheBrowserKeepsTheStatement() {
        String traceId = storedQuery("orders-db");
        openQuery(traceId, "queries");

        assertThat(overlay.evaluate("root => root.querySelector('" + LINK + "').getAttribute('href')"))
                .isEqualTo("#sql-studio?trace=" + traceId + "&span=query");
        overlay.click(LINK);
        awaitOpened();

        assertThat(page.url()).endsWith("#sql-studio");
        assertThat(
                        page.evaluate(
                                "() => JSON.stringify([{...localStorage}, {...sessionStorage}, history.state, document.cookie])"))
                .asString()
                .doesNotContain("Neil")
                .doesNotContain("person");
    }

    @Test
    void aStatementInTheUrlIsIgnored() {
        openDashboard("#sql-studio?sql=drop%20table%20person", Dashboard.tabReadySelector("sql-studio"));
        // a second whole load, so whatever the first one started has had its answer
        refreshLeavingFocusInPlace("**/peekaboot/api/sql-studio/data-sources");

        assertThat(page.inputValue(EDITOR)).isEmpty();
        assertThat(page.textContent(NOTE)).isEmpty();
    }

    /** The link is used up, or every refresh would put the captured statement over what the reader wrote. */
    @Test
    void neitherARefreshNorAReloadBringsTheStatementBack() {
        openLink(storedQuery("orders-db"), "query");
        assertUsedUp();
    }

    /** No link of the dashboard has such a segment, but an address typed by hand can. */
    @Test
    void anAddressWithAFurtherSegmentIsUsedUpToo() {
        openDashboard(
                "#sql-studio/x?trace=" + storedQuery("orders-db") + "&span=query",
                Dashboard.tabReadySelector("sql-studio"));
        assertUsedUp();
    }

    private void assertUsedUp() {
        awaitOpened();
        assertThat(page.url()).endsWith("#sql-studio");
        page.fill(EDITOR, "select 2");

        refreshLeavingFocusInPlace("**/peekaboot/api/sql-studio/data-sources");
        assertThat(page.inputValue(EDITOR)).isEqualTo("select 2");

        page.reload();
        page.waitForSelector(Dashboard.tabReadySelector("sql-studio"));
        assertThat(page.inputValue(EDITOR)).doesNotContain("Neil");
    }

    // --- Over another statement -----------------------------------------------------------

    @Test
    void anotherStatementIsReplacedOnlyOnRequest() {
        openOver("select 1");
        page.waitForSelector(REPLACE_WARNING);

        assertThat(page.textContent(REPLACE_WARNING + " p"))
                .isEqualTo("The query from the trace will replace the statement you entered.");
        assertThat(page.textContent(NOTE)).isEmpty();
        assertUntouched("select 1");

        page.click(REPLACE);
        awaitOpened();

        assertThat(page.inputValue(EDITOR)).isEqualTo(FILLED);
        assertThat(page.textContent(NOTE))
                .isEqualTo("Opened from a trace. Nothing has run. 1 value is left to fill in, shown as ?.");
        assertThat(page.inputValue(SOURCE)).isEqualTo(INVENTORY);
        assertThat(page.isChecked(COMMIT)).isFalse();
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();
        assertThat(posts).isEmpty();
    }

    @Test
    void keepMineLeavesEverythingAsItIs() {
        page.route("**/peekaboot/api/sql-studio/run", Route::abort);
        openStudioWith("select 1");
        studio.run("select 1");
        String result = page.innerHTML(RESULT);
        page.check(COMMIT);
        followLink(storedQuery("inventory-db"), "query");

        page.click(KEEP_MINE);

        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();
        assertUntouched("select 1");
        assertThat(page.innerHTML(RESULT)).isEqualTo(result).isNotEmpty();
        assertThat(page.textContent(NOTE)).isEmpty();
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
    }

    /** Also the query itself, whose line breaks the editor stores in its own way. */
    @ParameterizedTest
    @ValueSource(strings = {"", " \n ", "select 1\nfrom person"})
    void aBlankEditorOrTheSameQueryNeedsNoWarning(String entered) {
        String traceId = stored(id -> List.of(
                TraceShapes.httpRoot(id, "/persons").at(0, 20).build(),
                TraceShapes.query(id, "query", "root", "h2", "select 1\r\nfrom person")
                        .tag("jdbc.datasource.name", "inventory-db")
                        .at(5, 2)
                        .build()));
        openStudioWith(entered);
        page.check(COMMIT);

        followLink(traceId, "query");
        awaitOpened();

        assertThat(page.inputValue(EDITOR)).isEqualTo("select 1\nfrom person");
        assertThat(page.inputValue(SOURCE)).isEqualTo(INVENTORY);
        assertThat(page.isChecked(COMMIT)).isFalse();
        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();
    }

    @Test
    void typingLeavesTheWarningAndReplaceTakesTheNewerText() {
        openOver("select 1");
        page.waitForSelector(REPLACE_WARNING);

        page.fill(EDITOR, "select 2");
        assertThat(page.isVisible(REPLACE_WARNING)).isTrue();
        assertUntouched("select 2");
        page.click(REPLACE);
        awaitOpened();

        assertThat(page.inputValue(EDITOR)).isEqualTo(FILLED);
    }

    @ParameterizedTest
    @ValueSource(strings = {RUN, EXPLAIN, FORMAT})
    void usingTheStatementKeepsIt(String button) {
        page.route("**/peekaboot/api/sql-studio/{run,explain,format}", Route::abort);
        openOver("select 1");
        page.waitForSelector(REPLACE_WARNING);

        page.click(button);
        studio.awaitIdle();

        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();
        assertThat(page.inputValue(EDITOR)).isEqualTo("select 1");
        assertThat(page.inputValue(SOURCE)).isEqualTo(ORDERS);
    }

    @Test
    void aStatementFromTheHistoryEndsTheWarning() {
        page.route("**/peekaboot/api/sql-studio/run", Route::abort);
        openStudioWith("select 1");
        studio.run("select 1");
        page.fill(EDITOR, "select 2");
        followLink(storedQuery("inventory-db"), "query");
        page.waitForSelector(REPLACE_WARNING);

        page.click(HISTORY);
        page.click(HISTORY_ENTRIES);

        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();
        assertThat(page.inputValue(EDITOR)).isEqualTo("select 1");
        assertThat(page.inputValue(SOURCE)).isEqualTo(ORDERS);
    }

    @Test
    void theWarningIsForTheLaterOfTwoLinks() {
        String late = storedQuery("orders-db");
        openOver("select 1");
        page.waitForSelector(REPLACE_WARNING);
        ParkedRequest answer = parkFirst("**/peekaboot/api/traces/" + late);
        followLink(late, "query");
        answer.awaitParked();
        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();

        followLink(storedQuery("inventory-db"), "query");
        page.waitForSelector(REPLACE_WARNING);
        page.waitForResponse("**/peekaboot/api/traces/" + late, answer::resume).finished();
        page.evaluate("() => new Promise(resolve => setTimeout(resolve))");

        assertThat(page.locator(REPLACE_WARNING).count()).isEqualTo(1);
        page.click(REPLACE);
        awaitOpened();
        assertThat(page.inputValue(SOURCE)).isEqualTo(INVENTORY);
    }

    @Test
    void aLaterLinkToAQueryThatIsGoneEndsTheWarning() {
        openOver("select 1");
        page.waitForSelector(REPLACE_WARNING);

        followLink("0123456789abcdef0123456789abcdef", "query");
        page.waitForSelector(NOTE + ":text('no longer')");

        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();
        assertUntouched("select 1");
    }

    /** The Enter that followed the link may come again, and must then press the button that changes nothing. */
    @Test
    void theKeyboardReachesBothButtonsAndStartsOnTheHarmlessOne() {
        openOver("select 1");
        page.waitForSelector(KEEP_MINE + ":focus");
        page.keyboard().press("Shift+Tab");
        page.waitForSelector(REPLACE + ":focus");
        page.keyboard().press("Tab");
        page.waitForSelector(KEEP_MINE + ":focus");

        page.keyboard().press("Enter");

        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();
        assertUntouched("select 1");
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
    }

    /** The key that followed the link is still down when the focus arrives. */
    @Test
    void aHeldEnterLeavesTheWarning() {
        openStudioWith("select 1");
        page.evaluate("() => document.activeElement.blur()");
        page.keyboard().down("Enter");
        followLink(storedQuery("inventory-db"), "query");
        page.waitForSelector(KEEP_MINE + ":focus");

        page.keyboard().down("Enter");
        page.keyboard().up("Enter");

        assertThat(page.isVisible(REPLACE_WARNING)).isTrue();
    }

    /** The key is still down when the focus reaches the editor, where it would type over the selection. */
    @ParameterizedTest
    @ValueSource(strings = {REPLACE, KEEP_MINE})
    void anEnterHeldOnEitherButtonTypesNothing(String button) {
        openStudioWith("select");
        page.locator(EDITOR).press("End");
        page.keyboard().press("Enter");
        page.keyboard().type("1");
        page.locator(EDITOR).selectText();
        followLink(storedQuery("inventory-db"), "query");
        page.waitForSelector(REPLACE_WARNING);
        page.focus(button);

        holdEnter();

        assertThat(page.inputValue(EDITOR)).isEqualTo(REPLACE.equals(button) ? FILLED : "select\n1");
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
        page.keyboard().press("End");
        page.keyboard().press("Enter");
        assertThat(page.inputValue(EDITOR)).endsWith("\n");
    }

    @Test
    void anEnterHeldOnAStatementOfTheHistoryTypesNothing() {
        page.route("**/peekaboot/api/sql-studio/run", Route::abort);
        openStudioWith("select 1");
        studio.run("select 1");
        page.locator(EDITOR).selectText();
        page.click(HISTORY);
        page.focus(HISTORY_ENTRIES);

        holdEnter();

        assertThat(page.inputValue(EDITOR)).isEqualTo("select 1");
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
    }

    @Test
    void anEnterHeldInTheEditorStillRepeats() {
        openStudioWith("");
        page.focus(EDITOR);

        holdEnter();

        assertThat(page.inputValue(EDITOR)).isEqualTo("\n\n\n");
    }

    /** What stands below the warning moves up under the pointer, and how far depends on the width and the buttons there. */
    @ParameterizedTest
    @CsvSource({
        "Keep mine, 1280, true",
        "Keep mine, 1024, true",
        "Keep mine, 500, true",
        "Keep mine, 1280, false",
        "Keep mine, 375, false",
        "Replace, 1280, true",
        "Replace, 1024, true",
        "Replace, 500, true",
        "Replace, 320, true",
        "Replace, 1280, false",
        "Replace, 500, false",
        "Replace, 375, false"
    })
    void aDoubleClickPressesNothingElse(String button, int width, boolean timings) {
        openWarning(width, timings);

        page.dblclick(warningButton(button));

        assertPressedOnly(button);
    }

    /** Firefox and WebKit count each tap as a click of its own, and so does the mouse here in every engine. */
    @ParameterizedTest
    @CsvSource({"Keep mine, 1024, true", "Keep mine, 768, true", "Replace, 375, true", "Replace, 375, false"})
    void aSecondClickRightBehindTheFirstPressesNothingElse(String button, int width, boolean timings) {
        openWarning(width, timings);
        BoundingBox box = page.locator(warningButton(button)).boundingBox();
        double x = box.x + box.width / 2;
        double y = box.y + box.height / 2;

        page.mouse().click(x, y);
        clicksAreMadeAt(350);
        page.mouse().click(x + 6, y - 6);

        assertPressedOnly(button);
    }

    /** The second press begins in time and ends late, and a third one follows. */
    @Test
    void whatFollowsAnIgnoredPressIsIgnoredToo() {
        openWarning(1024, true);
        page.click(KEEP_MINE);

        clicksAreMadeAt(350);
        page.mouse().down();
        clicksAreMadeAt(450);
        page.mouse().up();
        clicksAreMadeAt(700);
        page.mouse().down();
        page.mouse().up();

        assertPressedOnly("Keep mine");
    }

    @ParameterizedTest
    @CsvSource({"Keep mine, 1024, true", "Keep mine, 768, true", "Replace, 375, true", "Replace, 375, false"})
    void aDoubleTapPressesNothingElse(String button, int width, boolean timings) {
        page.context().close();
        usePage(browser().newContext(newContextOptions().setHasTouch(true)).newPage());
        bindStudio();
        openWarning(width, timings);
        BoundingBox box = page.locator(warningButton(button)).boundingBox();
        double x = box.x + box.width / 2;
        double y = box.y + box.height / 2;

        page.touchscreen().tap(x, y);
        page.touchscreen().tap(x, y);

        assertPressedOnly(button);
    }

    /** Systems let the reader set a longer time for a double click, and the browser counts by it. */
    @Test
    void aSlowDoubleClickPressesNothingElse() {
        openWarning(1024, true);
        page.hover(KEEP_MINE);
        page.mouse().down();
        page.mouse().up();

        clicksAreMadeAt(700);
        page.mouse().down(new Mouse.DownOptions().setClickCount(2));
        page.mouse().up(new Mouse.UpOptions().setClickCount(2));

        assertPressedOnly("Keep mine");
    }

    @Test
    void aClickElsewhereRightBehindTheAnswerCounts() {
        page.route("**/peekaboot/api/sql-studio/run", Route::abort);
        openWarning(1024, true);

        page.click(KEEP_MINE);
        page.click(RUN);

        page.waitForSelector(RESULT + " .pk-callout");
        assertThat(posts).containsExactly("run");
    }

    /** A press by a key or a script has a detail of 0, whatever place it names. */
    @Test
    void aPressWithoutThePointerCountsAtOnce() {
        openWarning(1024, true);
        BoundingBox box = page.locator(KEEP_MINE).boundingBox();
        page.click(KEEP_MINE);

        page.locator(COMMIT)
                .evaluate(
                        "(control, place) => control.dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true, ...place}))",
                        Map.of("clientX", box.x + box.width / 2, "clientY", box.y + box.height / 2));

        assertThat(page.isChecked(COMMIT)).isFalse();
    }

    @Test
    void aClickOnTheSameSpotCountsLater() {
        openWarning(1024, true);
        page.hover(KEEP_MINE);
        page.mouse().down();
        page.mouse().up();

        clicksAreMadeAt(700);
        page.mouse().down();
        page.mouse().up();

        assertThat(page.isChecked(COMMIT)).isFalse();
    }

    /** Real clicks on a clock of the test's own, so that no slow machine turns two of them into a slow pair. */
    private void setClickClock() {
        clicksAreMadeAt(0);
        page.evaluate("() => ['mousedown', 'click'].forEach(type => window.addEventListener(type,"
                + " event => Object.defineProperty(event, 'timeStamp', {value: window.clickTime}), true))");
    }

    private void clicksAreMadeAt(int milliseconds) {
        page.evaluate("time => { window.clickTime = time; }", milliseconds);
    }

    private void openWarning(int width, boolean timings) {
        serveJsonRewrittenBy(
                "**/peekaboot/api/sql-studio/data-sources",
                answer -> answer.withArray("dataSources")
                        .forEach(source -> ((ObjectNode) source).put("timings", timings)));
        page.setViewportSize(width, 812);
        openOver("select 1");
        page.waitForSelector(REPLACE_WARNING);
        assertThat(page.isVisible(TIMINGS)).isEqualTo(timings);
        setClickClock();
    }

    private static String warningButton(String text) {
        return REPLACE_WARNING + " button:text-is('" + text + "')";
    }

    private void assertPressedOnly(String button) {
        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();
        // Playwright reports a request late, but never behind the answer to a younger one
        page.evaluate("() => fetch(location.href).then(answer => answer.text())");
        assertThat(posts).isEmpty();
        assertThat(page.isChecked(COMMIT)).isEqualTo("Keep mine".equals(button));
        assertThat(page.isVisible(HISTORY_ENTRIES)).isFalse();
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
    }

    @Test
    void aDoubleClickThatBeganElsewhereCountsTwice() {
        openOver("select 1");
        page.click(KEEP_MINE);

        page.dblclick(COMMIT);

        assertThat(page.isChecked(COMMIT)).isTrue();
    }

    // --- When it does not work out -------------------------------------------------------

    @ParameterizedTest
    @CsvSource({
        "0123456789abcdef0123456789abcdef, query, The trace of this query is no longer stored.",
        "a%2F..%2Fb, query, The trace of this query is no longer stored.",
        ", gone, This query is no longer in its trace."
    })
    void aQueryThatIsGoneSaysSoAndLeavesTheEditor(String traceId, String spanId, String message) {
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        page.fill(EDITOR, "select 1");
        String trace = traceId == null ? storedQuery("orders-db") : traceId;

        followLink(trace, spanId);
        page.waitForSelector(NOTE + ":text('no longer')");

        assertThat(page.textContent(NOTE)).isEqualTo(message);
        assertThat(page.inputValue(EDITOR)).isEqualTo("select 1");
        assertThat(page.isVisible(REPLACE_WARNING)).isFalse();
        assertThat(page.url()).endsWith("#sql-studio");
    }

    @Test
    void aFailedRequestSaysWhy() {
        String traceId = storedQuery("orders-db");
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        page.route("**/peekaboot/api/traces/" + traceId, route -> route.abort());

        followLink(traceId, "query");
        page.waitForSelector(NOTE + ":text('could not be loaded')");

        assertThat(page.textContent(NOTE)).startsWith("The query could not be loaded: ");
        assertThat(page.inputValue(EDITOR)).isEmpty();
    }

    @Test
    void anUnknownPoolLeavesTheSelectionAndSaysSo() {
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        studio.selectSource(INVENTORY);

        followLink(storedQuery("reporting-db"), "query");
        awaitOpened();

        assertThat(page.inputValue(SOURCE)).isEqualTo(INVENTORY);
        assertThat(page.textContent(NOTE))
                .contains("The query ran on “reporting-db”, which matches no single data source here."
                        + " Check the selected one before you run it.");
    }

    /** As after a restart: the trace's call target names no data source, and the server matches it to this run's. */
    @Test
    void anEarlierRunsQueryTakesTheServersMatchAndSaysSo() {
        String traceId = storedQuery("inventory-db");
        serveJsonRewrittenBy(
                "**/peekaboot/api/traces/" + traceId,
                trace -> trace.findParents("call").stream()
                        .map(span -> span.path("call"))
                        .filter(JsonNode::isObject)
                        .forEach(call -> ((ObjectNode) call).remove("dataSource")));
        serveJsonRewrittenBy(
                "**/peekaboot/api/sql-studio/data-sources/match?**", match -> match.put("earlierRun", true));
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        studio.selectSource(ORDERS);

        followLink(traceId, "query");
        awaitOpened();

        assertThat(page.inputValue(SOURCE)).isEqualTo(INVENTORY);
        assertThat(page.textContent(NOTE))
                .contains("The trace is from an earlier run. Peekaboot matched the query to this run’s data sources.");
    }

    /** Whoever still types must not press a button by it, so the focus stays in the editor. */
    @Test
    void whatTheReaderTypedMeanwhileIsReplacedOnlyOnRequest() {
        String traceId = storedQuery("orders-db");
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        ParkedRequest answer = parkFirst("**/peekaboot/api/traces/" + traceId);
        page.focus(EDITOR);
        followLink(traceId, "query");
        answer.awaitParked();

        page.fill(EDITOR, "select 1");
        answer.resume();
        page.waitForSelector(REPLACE_WARNING);

        assertThat(page.inputValue(EDITOR)).isEqualTo("select 1");
        assertThat(page.textContent(NOTE)).isEmpty();
        assertThat(studio.focusedId()).isEqualTo("sql-studio-editor");
    }

    @Test
    void theFocusStaysWhereTheReaderPutItMeanwhile() {
        String traceId = storedQuery("orders-db");
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        ParkedRequest answer = parkFirst("**/peekaboot/api/traces/" + traceId);
        followLink(traceId, "query");
        answer.awaitParked();

        page.focus(COMMIT);
        answer.resume();
        awaitOpened();

        assertThat(page.inputValue(EDITOR)).isEqualTo(FILLED);
        assertThat(studio.focusedId()).isEqualTo("sql-studio-commit");
    }

    @Test
    void theLaterOfTwoLinksWins() {
        String first = storedQuery("orders-db");
        String second = storedQuery("inventory-db");
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        ParkedRequest answer = parkFirst("**/peekaboot/api/traces/" + first);
        followLink(first, "query");
        answer.awaitParked();
        followLink(second, "query");
        awaitOpened();

        page.waitForResponse("**/peekaboot/api/traces/" + first, answer::resume).finished();
        page.evaluate("() => new Promise(resolve => setTimeout(resolve))");

        assertThat(page.inputValue(SOURCE)).isEqualTo(INVENTORY);
    }

    // --- Looks and access ----------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(
            value = ColorScheme.class,
            names = {"LIGHT", "DARK"})
    void theLinkIsAccessibleInBothTabs(ColorScheme scheme) {
        emulateOsColorScheme(scheme);
        String traceId = storedQuery("orders-db");
        for (String tab : List.of("queries", "spans")) {
            openQuery(traceId, tab);

            assertThat(new AxeBuilder(page)
                            .include("#peekaboot-trace-overlay")
                            .withTags(List.of("wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"))
                            .analyze()
                            .getViolations())
                    .as(tab)
                    .isEmpty();
            assertThat((Double) overlay.evaluate(
                            "root => root.querySelector('" + LINK + "').getBoundingClientRect().height + 0.01"))
                    .isGreaterThanOrEqualTo(24);
        }
    }

    /** The region is there before its text, or a screen reader could miss it. */
    @Test
    void theWarningIsAnnouncedAndFitsAPhone() {
        page.setViewportSize(375, 812);
        openStudioWith("select 1");
        assertThat(page.getAttribute("#sql-studio-replace", "role")).isEqualTo("alert");
        assertThat(page.textContent("#sql-studio-replace")).isEmpty();

        followLink(storedQuery("orders-db"), "query");
        page.waitForSelector(REPLACE_WARNING);

        assertThat(page.getByRole(
                                AriaRole.BUTTON,
                                new Page.GetByRoleOptions().setName("Keep mine").setExact(true))
                        .getAttribute("aria-describedby"))
                .isEqualTo(page.getAttribute(REPLACE_WARNING + " p", "id"));
        assertThat(studio.pageOverflow()).isZero();
    }

    // --- Helpers -------------------------------------------------------------------------

    /** Shows the statement of the trace's one query, in the Queries tab or in its span's panel. */
    private void openQuery(String traceId, String tab) {
        openTraceDeepLink(traceId, "/" + tab);
        if ("spans".equals(tab)) {
            overlay.waitFor(".pk-span-query-toggle");
            overlay.click(".pk-span-query-toggle");
        }
        overlay.waitFor(".pk-sql__actions");
    }

    private void openLink(String traceId, String spanId) {
        openDashboard("#sql-studio?trace=" + traceId + "&span=" + spanId, Dashboard.tabReadySelector("sql-studio"));
    }

    /** As a click on a link does, in the page that is open. */
    private void followLink(String traceId, String spanId) {
        page.evaluate("hash => { location.hash = hash; }", "#sql-studio?trace=" + traceId + "&span=" + spanId);
    }

    /** Opens the studio with {@code sql} typed on ORDERS and the tick set, and follows the link to a query on INVENTORY. */
    private void openOver(String sql) {
        openStudioWith(sql);
        page.check(COMMIT);
        followLink(storedQuery("inventory-db"), "query");
    }

    private void openStudioWith(String sql) {
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        studio.selectSource(ORDERS);
        page.fill(EDITOR, sql);
    }

    /** A down of a key that is down already is a repeat. */
    private void holdEnter() {
        for (int down = 0; down < 3; down++) {
            page.keyboard().down("Enter");
        }
        page.keyboard().up("Enter");
    }

    private void assertUntouched(String sql) {
        assertThat(page.inputValue(EDITOR)).isEqualTo(sql);
        assertThat(page.inputValue(SOURCE)).isEqualTo(ORDERS);
        assertThat(page.isChecked(COMMIT)).isTrue();
    }

    private void awaitOpened() {
        page.waitForSelector(NOTE + ":text('Opened from a trace')");
    }

    private String storedQuery(String pool) {
        return stored(traceId -> queryOn(traceId, pool));
    }

    private static List<SpanData> queryOn(String traceId, String pool) {
        return List.of(
                TraceShapes.httpRoot(traceId, "/persons").at(0, 20).build(),
                TraceShapes.query(traceId, "query", "root", "h2", SQL)
                        .named("SELECT person")
                        .tag("jdbc.datasource.name", pool)
                        .tag(QueryParameterTags.PARAMETERS_TAG, PARAMETERS)
                        .at(5, 2)
                        .build());
    }
}
