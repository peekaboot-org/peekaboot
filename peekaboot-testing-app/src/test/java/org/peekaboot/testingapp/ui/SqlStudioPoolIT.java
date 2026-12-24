package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.testingapp.ui.SqlStudioPage.COMMIT;
import static org.peekaboot.testingapp.ui.SqlStudioPage.EDITOR;
import static org.peekaboot.testingapp.ui.SqlStudioPage.FAILURE;
import static org.peekaboot.testingapp.ui.SqlStudioPage.ORDERS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.POOL;
import static org.peekaboot.testingapp.ui.SqlStudioPage.RUN;
import static org.peekaboot.testingapp.ui.SqlStudioPage.SUMMARY;

import com.microsoft.playwright.Mouse;
import com.microsoft.playwright.Page;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** The SQL Studio tab on a pool and a database of its own, which its tests use up and change. */
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.hikari.maximum-pool-size=3",
            "spring.datasource.hikari.minimum-idle=3",
            "spring.datasource.hikari.connection-timeout=500",
            "peekaboot.sql-studio.timeout=1s"
        })
class SqlStudioPoolIT extends PlaywrightTestBase {

    private static final String DATA_SOURCES = "**/peekaboot/api/sql-studio/data-sources";

    @Autowired
    private DataSource dataSource;

    private SqlStudioPage studio;

    @BeforeEach
    void openStudio() {
        studio = new SqlStudioPage(page);
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        studio.selectSource(ORDERS);
    }

    @Test
    void thePoolsLevelIsNamedAndFollowsARefreshAndARun() throws SQLException {
        awaitIdleTile("3", "OK");
        try (Connection first = dataSource.getConnection();
                Connection second = dataSource.getConnection()) {
            page.click("#refresh-btn");
            awaitIdleTile("1", "Low");

            try (Connection third = dataSource.getConnection()) {
                // the run finds no connection, and its end brings the numbers up to date
                studio.run("select 1");
                awaitIdleTile("0", "Exhausted");
                assertThat(page.textContent(FAILURE)).isNotBlank();
                assertThat(first.isValid(1) && second.isValid(1) && third.isValid(1))
                        .isTrue();
            }
        }

        studio.run("select 42 as answer");
        assertThat(studio.cells()).containsExactly("42");
        awaitIdleTile("3", "OK");
    }

    @Test
    void theTickCommitsOneStatementAndThenClearsItself() {
        page.check(COMMIT);
        studio.run("create table studio_note (text varchar(20))");
        assertThat(page.textContent(SUMMARY)).startsWith("DoneCommitted");
        assertThat(page.isChecked(COMMIT)).isFalse();

        studio.run("insert into studio_note values ('rolled back')");
        assertThat(page.textContent(SUMMARY)).startsWith("1 row changedRolled back");

        page.check(COMMIT);
        studio.run("insert into studio_note values ('kept')");
        assertThat(page.textContent(SUMMARY)).startsWith("1 row changedCommitted");
        assertThat(page.isChecked(COMMIT)).isFalse();

        studio.run("select text from studio_note");
        assertThat(studio.cells()).containsExactly("kept");
    }

    /** A fast statement has ended by the time of the second click, which would then run it again without the tick. */
    @Test
    void aDoubleClickCommitsAFastStatementOnce() {
        String table = noteTable("double_click");
        List<String> posts = studio.recordPosts();
        page.fill(EDITOR, "insert into " + table + " values ('once')");
        page.check(COMMIT);

        page.click(RUN);
        studio.awaitRunnable();
        // the count makes it the second click of a double click, however slow the machine
        page.hover(RUN);
        page.mouse().down(new Mouse.DownOptions().setClickCount(2));
        page.mouse().up(new Mouse.UpOptions().setClickCount(2));
        refreshLeavingFocusInPlace(DATA_SOURCES);

        assertThat(posts).containsExactly("run");
        assertThat(page.textContent(SUMMARY)).startsWith("1 row changedCommitted");
        studio.run("select text from " + table);
        assertThat(studio.cells()).containsExactly("once");
    }

    @ParameterizedTest
    @CsvSource({"button, #sql-studio-run,", "keys, #sql-studio-editor, Control"})
    void aHeldEnterCommitsOnce(String name, String focused, String modifier) {
        String table = noteTable("held_" + name);
        List<String> posts = studio.recordPosts();
        page.fill(EDITOR, "insert into " + table + " values ('once')");
        page.check(COMMIT);
        page.focus(focused);
        if (modifier != null) {
            page.keyboard().down(modifier);
        }

        page.keyboard().down("Enter");
        for (int repeat = 0; repeat < 3; repeat++) {
            studio.awaitRunnable();
            // still down, so the browser reports a repeat
            page.keyboard().down("Enter");
        }
        page.keyboard().up("Enter");
        if (modifier != null) {
            page.keyboard().up(modifier);
        }
        refreshLeavingFocusInPlace(DATA_SOURCES);

        assertThat(posts).containsExactly("run");
        assertThat(page.textContent(SUMMARY)).startsWith("1 row changedCommitted");
    }

    /** The button is Run again the moment the statement ends, and the click on its way is meant for Cancel. */
    @Test
    void aClickOnCancelThatComesTooLateRunsNothing() {
        List<String> posts = studio.recordPosts();
        page.evaluate("""
                selector => {
                    const button = document.querySelector(selector);
                    let cancelled = false;
                    new MutationObserver(() => {
                        if (button.textContent === 'Cancel') cancelled = true;
                        else if (cancelled) { cancelled = false; button.click(); }
                    }).observe(button, {childList: true});
                }""", RUN);
        studio.run("select 42 as answer");
        refreshLeavingFocusInPlace(DATA_SOURCES);

        assertThat(posts).containsExactly("run");
        assertThat(studio.cells()).containsExactly("42");
        studio.run("select 43 as answer");
        assertThat(studio.cells()).containsExactly("43");
    }

    /**
     * A browser sends a POST again by itself when its reused connection drops before the answer, and shows what the
     * second one got. Chromium does, the other engines are not known to.
     */
    @Tag("chromium-only")
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aRequestTheBrowserSendsAgainRunsOnce(boolean commit) throws IOException {
        String table = noteTable("resent_" + commit);
        try (AnswerDroppingProxy proxy = new AnswerDroppingProxy(port, "/peekaboot/api/sql-studio/run")) {
            baseUrl = "http://localhost:" + proxy.port();
            openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
            studio.selectSource(ORDERS);
            page.setChecked(COMMIT, commit);

            studio.run("insert into " + table + " values ('sent')");

            assertThat(proxy.posts()).as("the browser sent it again").isGreaterThan(1);
            assertThat(page.textContent(FAILURE))
                    .startsWith("This statement was already received.")
                    .contains(commit ? "Its outcome is not known here" : "SQL Studio does not commit its changes");
            studio.run("select count(*) from " + table);
            assertThat(studio.cells()).containsExactly(commit ? "1" : "0");
        }
    }

    /** A committed table of the test's own, with one column of text. */
    private String noteTable(String name) {
        page.check(COMMIT);
        studio.run("create table " + name + " (text varchar(20))");
        studio.awaitRunnable();
        return name;
    }

    @Test
    void aStatementPastTheTimeoutShowsTheServersOwnWords() {
        studio.run(SqlStudioPage.ENDLESS);

        assertThat(page.textContent(FAILURE)).isEqualTo("The statement was stopped after 1 second.");
    }

    /** Well ahead of the dashboard's own refresh every 30 seconds, which would hide a run that brings no numbers. */
    private void awaitIdleTile(String idle, String level) {
        page.waitForSelector(
                POOL + " .pk-insight-tile:has-text('Idle'):has(.pk-insight-tile__value:text-is('" + idle
                        + "')):has(.pk-badge:text-is('" + level + "'))",
                new Page.WaitForSelectorOptions().setTimeout(10_000));
    }
}
