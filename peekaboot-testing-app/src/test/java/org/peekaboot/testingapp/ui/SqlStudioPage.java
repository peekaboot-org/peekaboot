package org.peekaboot.testingapp.ui;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Request;
import java.util.ArrayList;
import java.util.List;

/** The dashboard's SQL Studio tab (dashboard/tabs/sql-studio.js), driven the way a reader drives it. */
final class SqlStudioPage {

    /** The two data sources of the testing app, by bean name. */
    static final String ORDERS = "dataSource";

    static final String INVENTORY = "inventoryDataSource";

    /** Takes H2 far longer than any test waits, so only a cancel or a timeout ends it. */
    static final String ENDLESS = "select sum(x) from system_range(1, 1000000000000)";

    static final String SOURCE = "#sql-studio-source";
    static final String CARD = "#sql-studio-card";
    static final String CARD_TOGGLE = CARD + " .pk-card__header button";
    static final String POOL = "#sql-studio-pool";
    static final String EDITOR = "#sql-studio-editor";
    static final String NOTE = "#sql-studio-note";
    static final String REPLACE_WARNING = "#sql-studio-replace .pk-callout--warning";
    static final String REPLACE = REPLACE_WARNING + " button:text-is('Replace')";
    static final String KEEP_MINE = REPLACE_WARNING + " button:text-is('Keep mine')";
    static final String RUN = "#sql-studio-run";
    static final String EXPLAIN = "#sql-studio-explain";
    static final String TIMINGS = "#sql-studio-explain-timings";
    static final String FORMAT = "#sql-studio-format";
    static final String HISTORY = "#sql-studio-history";
    static final String HISTORY_ENTRIES = "#sql-studio-history-list button";
    static final String COMMIT = "#sql-studio-commit";
    static final String STATUS = "#sql-studio-status";
    static final String RESULT = "#sql-studio-result";
    static final String SUMMARY = RESULT + " .pk-sql-summary";
    static final String CELLS = RESULT + " tbody td";
    static final String FAILURE = RESULT + " .pk-sql-failure";

    static final String FINDINGS = RESULT + " .pk-plan-findings li";
    static final String STEPS = RESULT + " .pk-plan__step";
    static final String LEGEND = RESULT + " .pk-plan-legend";
    static final String RAW_PLAN = RESULT + " .pk-sql-raw-plan";
    static final String UNREAD = RESULT + " .pk-sql-unread-plan";

    private final Page page;

    SqlStudioPage(Page page) {
        this.page = page;
    }

    void selectSource(String name) {
        page.selectOption(SOURCE, name);
    }

    /** Runs {@code sql} with the button and waits for its answer. */
    void run(String sql) {
        page.fill(EDITOR, sql);
        page.click(RUN);
        awaitIdle();
    }

    /** Presses {@code button}, one of the two Explains, for {@code sql} and waits for the answer. */
    void explain(String button, String sql) {
        page.fill(EDITOR, sql);
        page.click(button);
        awaitIdle();
    }

    /** Starts {@code sql} and waits until Cancel is on offer. */
    void start(String sql) {
        page.fill(EDITOR, sql);
        page.click(RUN);
        page.waitForSelector(RUN + ":text-is('Cancel')");
    }

    /** The click or key that started a statement turned Run into Cancel already, so Run means it ended. */
    void awaitIdle() {
        page.waitForSelector(RUN + ":text-is('Run')");
    }

    /** Run takes a click again only a moment after a statement ended. */
    void awaitRunnable() {
        page.waitForSelector(RUN + ":text-is('Run'):not([aria-disabled])");
    }

    /** The routes of the POSTs the page sends from here on, in order. */
    List<String> recordPosts() {
        List<String> posts = new ArrayList<>();
        page.onRequest(request -> recordPost(posts, request));
        return posts;
    }

    private static void recordPost(List<String> posts, Request request) {
        if ("POST".equals(request.method())) {
            posts.add(request.url().substring(request.url().lastIndexOf('/') + 1));
        }
    }

    List<String> cells() {
        return page.locator(CELLS).allTextContents();
    }

    String focusedId() {
        return (String) page.evaluate("() => document.activeElement.id");
    }

    /** How far the page itself scrolls sideways, which only a box inside it may. */
    int pageOverflow() {
        return (int) page.evaluate("() => document.documentElement.scrollWidth - document.documentElement.clientWidth");
    }
}
