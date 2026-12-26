package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.Clip;
import com.microsoft.playwright.options.ScreenshotAnimations;
import com.microsoft.playwright.options.ScreenshotScale;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Captures the screenshots the peekaboot.org website ships. A tool, not a test: it asserts
 * only that it produced files, and it is deliberately <strong>not</strong> named
 * {@code *Test} so surefire's default includes never pick it up.
 *
 * <pre>
 * mvn -pl peekaboot-testing-app -am test \
 *     -Dtest=ScreenshotCapture \
 *     -Dsurefire.failIfNoSpecifiedTests=false \
 *     -Dpeekaboot.screenshots.out=/absolute/output/dir
 * </pre>
 *
 * <p>Runs under the {@code screenshots} profile (real Postgres via Docker Compose, Flyway
 * on) so every dashboard tab has genuine content. Docker must be running.
 *
 * <p>The Lifecycle tab gets a seeded run history the same way {@link LifecycleTabIT} does
 * (storage on, pointed at a temp directory holding a {@link LifecycleHistoryFixture}): a
 * JUnit launch is never a local run, so storage is off under this profile and the tab
 * would otherwise photograph the application's own run as its only row. The context is
 * closed with the class for the reason {@code LifecycleTabIT} gives: the storage
 * directory dies with the class, and a cached context would keep writing into it.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
// inheritProfiles = false: PlaywrightTestBase's @TestingAppTest carries @ActiveProfiles("test") -
// merging that in (the default) would activate both "test" and "screenshots", and Spring Boot's
// last-profile-wins rule applies to the *resolved* order rather than declaration order,
// so "test"'s H2/Flyway-disabled settings would override this profile's Postgres config.
@SuppressWarnings("PMD.ClassNamingConventions") // run on demand, so deliberately not named *Test
@ActiveProfiles(profiles = "screenshots", inheritProfiles = false)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ScreenshotCapture extends PlaywrightTestBase {

    private static final String OUTPUT_PROPERTY = "peekaboot.screenshots.out";
    private static final int VIEWPORT_WIDTH = 1440;
    private static final int VIEWPORT_HEIGHT = 900;
    private static final int BAR_CROP_MARGIN = 16;

    // Insights is deliberately not in this list: its charts fill from a ring the server
    // samples on a fixed cadence, so it is captured last, once that ring holds enough
    // history to draw a line (see captureInsights) - not in strip order between Overview
    // and Lifecycle, which would photograph a chart with one or two points. The tabs
    // here are ordered to match the tab strip's own order (see dashboard/main.js's TABS
    // array).
    private static final String OVERVIEW_TAB = "overview";
    private static final String TRACES_TAB = "traces";

    private static final List<String> DASHBOARD_TABS = List.of(
            OVERVIEW_TAB,
            "lifecycle",
            TRACES_TAB,
            "meters",
            "environment",
            "flyway",
            "liquibase",
            "loggers",
            "config",
            "scheduled-tasks");

    private static final String INSIGHTS_TAB = "insights";

    private static final String SQL_STUDIO_TAB = "sql-studio";

    /** Reads one of 40 products without an index, so over {@link #ADD_ORDERS} its plan has a finding. */
    private static final String STUDIO_QUERY = """
            select o.reference, o.status, sum(l.quantity * l.unit_price) as total
            from customer_order o
            join order_line l on l.order_id = o.id
            where l.sku = 'GADGET-2'
            group by o.reference, o.status
            order by total desc""";

    /** The references continue the ones of the module's own migrations, and an order placed in the app never has one. */
    private static final String ADD_ORDERS = """
            with added as (
                insert into customer_order (reference, customer_id, status, placed_at)
                select 'PK-' || n, 1 + n % 3, (array['PLACED', 'SHIPPED', 'DELIVERED', 'DELIVERED'])[1 + n % 4],
                       timestamptz '2026-08-21 12:15:00+00' + (n - 1008) * interval '17 minutes'
                from generate_series(1009, 6000) n
                returning id, substr(reference, 4)::int as n
            )
            insert into order_line (order_id, sku, quantity, unit_price)
            select id, case when k < 20 then 'WIDGET-' || (k + 1) else 'GADGET-' || (k - 19) end,
                   1 + (n + line) % 3, 19.99 + k
            from (select id, n, line, (n * 7 + line * 13 + n / 40) % 40 as k
                  from added cross join generate_series(1, 4) line) lines""";

    private static final String REMOVE_ORDERS = """
            with removed as (
                delete from order_line using customer_order o
                where order_id = o.id and o.reference in (select 'PK-' || n from generate_series(1009, 6000) n)
            )
            delete from customer_order
            where reference in (select 'PK-' || n from generate_series(1009, 6000) n)""";

    /**
     * The header of one property group per tab that carries a masked value, keyed by tab
     * id. Both tabs render every group collapsed by
     * default, so without this, neither image ever shows a masked value or the reveal
     * control next to one - only collapsed headers.
     *
     * <p>Environment: the {@code application-screenshots.yml} property source, identified
     * by its Spring-assigned name rather than position - property source ordering is not
     * a contract this tool should depend on. Config: the {@code spring.datasource} group,
     * keyed by its {@code @ConfigurationProperties} prefix the same way. Both groups carry
     * the {@code spring.datasource.password} fixture set in that profile (see its own
     * comment) purely so there is a masked value to expand - deliberately not the
     * {@code systemProperties}/{@code systemEnvironment} groups, which on a developer's own
     * machine can carry masked entries whose key names alone (not values) are specific to
     * that machine or shell session and have no business in a published screenshot.
     */
    private static final Map<String, String> MASKED_GROUP_HEADER_SELECTOR = Map.of(
            "environment",
                    "#property-sources .pk-group[data-group-key*=\"application-screenshots.yml\"] .pk-group__header",
            "config", "#config-groups .pk-group[data-group-key=\"spring.datasource\"] .pk-group__header");

    /**
     * The "Show secrets" control for each tab in {@link #MASKED_GROUP_HEADER_SELECTOR},
     * scoped to that tab's own slot ({@code #env-unmask-slot}/{@code #config-unmask-slot})
     * even though the underlying reveal flag is one shared boolean page-wide (see
     * {@code shared/unmask-control.js}'s doc comment) - only the currently active tab's
     * copy of the button is visible for Playwright to click.
     */
    private static final Map<String, String> REVEAL_BUTTON_SELECTOR = Map.of(
            "environment", "#env-unmask-slot .pk-unmask-toggle", "config", "#config-unmask-slot .pk-unmask-toggle");

    /**
     * Where {@link #REVEAL_BUTTON_SELECTOR} and {@link #waitForRevealedRowValue} look for
     * the row that flips from masked to revealed - Config's {@code spring.datasource} group,
     * since the inventory DataSource's group holds a password too, and Environment's whole list;
     * rows render regardless of which group is expanded (rows exist in the DOM even
     * inside a collapsed group; see {@code UnmaskingControlEnabledIT}'s own doc comment),
     * and the property key each tab renders that row under. Config renders the key relative
     * to its group prefix ({@code password}); Environment renders the full property key
     * ({@code spring.datasource.password}) since a property source has no prefix to strip.
     */
    private static final Map<String, String> REVEALED_ROW_CONTAINER_SELECTOR =
            Map.of("environment", "#property-sources", "config", Dashboard.configGroup("spring.datasource"));

    private static final Map<String, String> REVEALED_ROW_KEY =
            Map.of("environment", "spring.datasource.password", "config", "password");

    /**
     * What {@code spring.datasource.password} reveals to - {@code compose.yml}'s own
     * {@code POSTGRES_PASSWORD}, already plaintext in this repository (see
     * {@code application-screenshots.yml}'s fixture comment). Waiting for this literal
     * value, rather than merely "not {@code ******} any more", pins the revealed shot to
     * exactly the one property this tool is permitted to reveal.
     */
    private static final String REVEALED_FIXTURE_VALUE = "sample_app_db_pwd";

    private static final String MASKED_VALUE = "******";

    /**
     * Seven seeded runs plus the application's own fit on the Lifecycle tab's first page
     * of 20, and between them show every badge the tab has: Running (the application's
     * own run), Unclean exit with a dash duration (run 2) and the dash downtime after
     * it, and Deployment for a version change (run 4) and a branch-and-commit change
     * (run 6). See {@link LifecycleHistoryFixture} for what each index means.
     */
    private static final LifecycleHistoryFixture LIFECYCLE_HISTORY = new LifecycleHistoryFixture(7, 2, 4, 6);

    /**
     * How many level-0 samples the Insights ring must hold before its charts are
     * photographed. The tab renders a chart as soon as any sample exists, but one or two
     * points on a full-width axis read as a broken chart; a dozen at the profile's level-0
     * interval (the defaults' 10 s, so about two minutes of history) draws a real line.
     */
    private static final int MIN_INSIGHTS_SAMPLES = 12;

    /**
     * The traceId of the flagship /orders N+1 request, read off that response's own
     * Server-Timing header in {@link #generateTraffic()} - see the field's use
     * in {@link #captureDashboardTabs} for why this is not simply "click the first item
     * in the traces list".
     */
    private String flagshipTraceId;

    /** The traceId of the /orders/enrich request whose {@code @Async} task {@link #generateTraffic()} dispatched. */
    private String asyncTraceId;

    @Autowired
    @Qualifier("dataSource")
    private DataSource dataSource;

    @TempDir
    static Path storageDir;

    @DynamicPropertySource
    static void lifecycleStorage(DynamicPropertyRegistry registry) {
        LIFECYCLE_HISTORY.register(registry, storageDir);
    }

    @Override
    protected Page browserContextPage() {
        return pageAtScale(1);
    }

    private Page pageAtScale(double deviceScaleFactor) {
        return browser()
                .newContext(newContextOptions()
                        .setViewportSize(VIEWPORT_WIDTH, VIEWPORT_HEIGHT)
                        .setDeviceScaleFactor(deviceScaleFactor))
                .newPage();
    }

    /** A killed run leaves its orders behind, and they would show in the images of the next one. */
    @BeforeEach
    void removeOrdersOfAnEarlierRun() throws SQLException {
        untracedDatabase().sql(REMOVE_ORDERS).update();
    }

    @Test
    @Order(1)
    void captureEverySurfaceButSqlStudio() throws Exception {
        Path outputDir = resolveOutputDir();

        List<String> themes = List.of("light", "dark");
        for (String theme : themes) {
            captureDashboardTabs(outputDir, theme);
            captureToolbar(outputDir, theme);
            captureErrorPage(outputDir, theme);
        }
        // last on purpose: everything above is history for the Insights ring to chart
        // (see MIN_INSIGHTS_SAMPLES), and the traffic it generated is what the HTTP and
        // datasource panels have to show
        for (String theme : themes) {
            captureInsights(outputDir, theme);
        }

        assertWritten(outputDir, expectedFileNames(themes));
    }

    /** Last, as the orders it adds must not show in any other image. */
    @Test
    @Order(2)
    void captureSqlStudio() throws Exception {
        Path outputDir = resolveOutputDir();
        JdbcClient database = untracedDatabase();

        try {
            database.sql(ADD_ORDERS).update();
            database.sql("analyze customer_order, order_line").update();
            captureStudioPlan(outputDir);
        } finally {
            database.sql(REMOVE_ORDERS).update();
        }

        assertWritten(
                outputDir,
                List.of(
                        "dashboard-sql-studio-light",
                        "dashboard-sql-studio-dark",
                        "dashboard-sql-studio-plan-light",
                        "dashboard-sql-studio-plan-dark"));
    }

    /** The pool itself, so the statements of this tool are no traces for the images to show. */
    private JdbcClient untracedDatabase() throws SQLException {
        return JdbcClient.create(dataSource.unwrap(HikariDataSource.class));
    }

    private static void assertWritten(Path outputDir, List<String> names) {
        for (String name : names) {
            assertThat(outputDir.resolve(name + ".png")).as(name).isRegularFile();
        }
    }

    /** The canonical file names the website ships (see the module README); a shot that silently did not happen fails here. */
    private static List<String> expectedFileNames(List<String> themes) {
        List<String> names = new ArrayList<>();
        for (String theme : themes) {
            for (String tabId : DASHBOARD_TABS) {
                names.add("dashboard-" + tabId + "-" + theme);
            }
            names.add("dashboard-" + INSIGHTS_TAB + "-" + theme);
            for (String tabId : REVEAL_BUTTON_SELECTOR.keySet()) {
                names.add("dashboard-" + tabId + "-revealed-" + theme);
            }
            names.add("trace-detail-" + theme);
            names.add("trace-detail-queries-" + theme);
            names.add("trace-detail-sql-" + theme);
            names.add("trace-detail-async-" + theme);
            names.add("toolbar-collapsed-" + theme);
            names.add("toolbar-bar-" + theme);
            names.add("error-page-" + theme);
        }
        return names;
    }

    private Path resolveOutputDir() throws Exception {
        String configured = System.getProperty(OUTPUT_PROPERTY);
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("-D" + OUTPUT_PROPERTY + "=<absolute-dir> is required; refusing to guess "
                    + "where to write screenshots");
        }
        Path dir = Path.of(configured);
        Files.createDirectories(dir);
        return dir;
    }

    private void captureDashboardTabs(Path outputDir, String theme) {
        newThemedPage(theme);
        generateTraffic();
        openDashboard();
        assertAllTabButtonsVisible();

        for (String tabId : DASHBOARD_TABS) {
            dashboard.openTab(tabId);
            if (OVERVIEW_TAB.equals(tabId)) {
                // Overview is the one tab that photographs the machine it ran on
                ScreenshotIdentityScrub.applyTo(page);
            }
            if (TRACES_TAB.equals(tabId)) {
                // an empty list counts as rendered for openTab, and an empty tab is not a shot
                page.waitForSelector(Dashboard.TRACE_ITEM);
            }
            expandMaskedGroupIfPresent(tabId);
            shoot(outputDir, "dashboard-" + tabId + "-" + theme);
            captureRevealedGroupIfPresent(outputDir, tabId, theme);
        }

        // Deep-link to the flagship /orders trace by id, via the hash (which re-navigates
        // regardless of which tab the loop above left active), rather than clicking the
        // list's first (most recent) entry: the Flyway tab's own migration-info lookup
        // opens a JDBC connection outside any request context, which Peekaboot captures
        // as its own root-level "connection" trace, and that trace sorts above /orders by
        // the time this runs.
        page.evaluate("id => { window.location.hash = '#traces/' + id; }", flagshipTraceId);
        overlay.awaitTrace(flagshipTraceId);
        // or the screenshot just shows "Loading trace data..."
        overlay.awaitLoaded();
        shoot(outputDir, "trace-detail-" + theme);

        // Spans and Queries are independent rendering paths - Spans shows span.name
        // (OpenTelemetry's own summary), Queries shows the SQL QueryExtractor extracts
        // (see docs/ARCHITECTURE.md's Query Extraction section). The overlay opens on Spans,
        // so without this click no shipped image has ever shown QueryExtractor's output. The
        // flagship /orders trace deep-linked above is deliberately the N+1 example, so it is
        // guaranteed to carry real queries to click across to.
        overlay.openTab("queries");
        overlay.waitFor(".pk-query-item");
        shoot(outputDir, "trace-detail-queries-" + theme);

        // The website's lead image shows the formatted statement with its real values.
        overlay.openTab("spans");
        openFormattedQueryPanel().scrollIntoViewIfNeeded();
        Fonts.awaitReady(page);
        shoot(outputDir, "trace-detail-sql-" + theme);

        // The whole trace rather than the async row's own ?root= subtree view: the shot is
        // about the task sitting under the request that dispatched it and outlasting it.
        page.evaluate("id => { window.location.hash = '#traces/' + id; }", asyncTraceId);
        overlay.awaitTrace(asyncTraceId);
        overlay.awaitLoaded();
        overlay.waitFor(".pk-span-async-chip");
        shoot(outputDir, "trace-detail-async-" + theme);
    }

    /**
     * The tab, and the plan of {@link #STUDIO_QUERY}, whose tree stays below the fold of the tab's own shot. The query
     * runs once for both themes, so their images show the same times.
     */
    private void captureStudioPlan(Path outputDir) {
        newThemedPage("light");
        openDashboard();
        dashboard.openTab(SQL_STUDIO_TAB);
        SqlStudioPage studio = new SqlStudioPage(page);
        studio.selectSource(SqlStudioPage.ORDERS);
        studio.explain(SqlStudioPage.TIMINGS, STUDIO_QUERY);
        page.waitForSelector(SqlStudioPage.STEPS);
        studio.awaitRunnable();
        shootStudio(outputDir, "light");
        page.click("#theme-toggle");
        shootStudio(outputDir, "dark");
    }

    private void shootStudio(Path outputDir, String theme) {
        page.evaluate("label => document.querySelector(label).scrollIntoView()", "label[for='sql-studio-editor']");
        shoot(outputDir, "dashboard-" + SQL_STUDIO_TAB + "-plan-" + theme);
        page.evaluate("() => window.scrollTo(0, 0)");
        shoot(outputDir, "dashboard-" + SQL_STUDIO_TAB + "-" + theme);
    }

    /**
     * Opens the first span's query panel whose statement has exactly one parameter set that fits
     * its placeholders (the Substitute toggle only exists then), else the first one, presses
     * Formatted and Substitute where offered, and returns the panel.
     */
    private Locator openFormattedQueryPanel() {
        Locator toggles = page.locator(".pk-span-query-toggle");
        toggles.first().waitFor();
        Locator panel = null;
        for (int i = 0; i < toggles.count() && panel == null; i++) {
            Locator candidate = openQueryPanel(toggles.nth(i));
            if (candidate.locator(".pk-sql__substitute").count() > 0) {
                panel = candidate;
            } else {
                toggles.nth(i).click();
            }
        }
        if (panel == null) {
            panel = openQueryPanel(toggles.first());
        }
        panel.locator(".pk-sql__format").click();
        Locator substitute = panel.locator(".pk-sql__substitute");
        if (substitute.count() > 0) {
            substitute.click();
        }
        return panel;
    }

    private Locator openQueryPanel(Locator toggle) {
        toggle.click();
        Locator panel = page.locator("#" + toggle.getAttribute("aria-controls"));
        // the SQL view is what the Substitute check reads, so it must have rendered first
        panel.locator(".pk-sql__code").waitFor();
        return panel;
    }

    /**
     * Fails loudly, naming every missing/hidden tab, rather than letting a later
     * page.click() time out on a selector that quietly never existed. insights, meters
     * and traces are gated on GET /api/features; a silently absent button would otherwise
     * look like an ordinary Playwright timeout with no clue which tab caused it.
     */
    private void assertAllTabButtonsVisible() {
        List<String> missing = new ArrayList<>();
        List<String> expected = new ArrayList<>(DASHBOARD_TABS);
        expected.add(INSIGHTS_TAB);
        expected.add(SQL_STUDIO_TAB);
        for (String tabId : expected) {
            if (!page.isVisible(Dashboard.tabButton(tabId))) {
                missing.add(tabId);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("dashboard tab button(s) missing or hidden, cannot capture: " + missing);
        }
    }

    /**
     * Photographs the Insights tab once its ring holds {@link #MIN_INSIGHTS_SAMPLES}
     * level-0 samples and every panel in the viewport has either drawn its chart or
     * declared itself empty. A chart exists as soon as uPlot has built it, so the wait is
     * for a canvas with a real width, not merely for the element; below-the-fold panels
     * are created lazily on scroll and are not part of the shot.
     */
    private void captureInsights(Path outputDir, String theme) {
        newThemedPage(theme);
        openDashboard();
        waitForInsightsHistory();

        dashboard.openTab(INSIGHTS_TAB);
        page.waitForFunction("""
                () => {
                    const inViewport = el => {
                        const box = el.getBoundingClientRect();
                        return box.bottom > 0 && box.top < window.innerHeight;
                    };
                    const panels = Array.from(document.querySelectorAll('#insights-panels .pk-insight-panel'))
                        .filter(inViewport);
                    return panels.length > 0 && panels.every(panel =>
                        panel.querySelector('.pk-insight-empty')
                            || Array.from(panel.querySelectorAll('canvas')).some(canvas => canvas.width > 0));
                }
                """, null, new Page.WaitForFunctionOptions().setTimeout(15000));
        shoot(outputDir, "dashboard-" + INSIGHTS_TAB + "-" + theme);
    }

    /**
     * Blocks until level 0 of the Insights ring holds {@link #MIN_INSIGHTS_SAMPLES}
     * samples, asking the same endpoint the tab itself loads its history from. The budget
     * is derived from the configured level-0 interval rather than assumed: a dozen ticks
     * plus one for the one in flight, so a profile with a slower cadence waits
     * proportionally longer instead of failing.
     */
    private void waitForInsightsHistory() {
        int intervalMs = awaitJson("/peekaboot/api/insights/config", "config => config", "the insights config")
                .path("levels")
                .get(0)
                .path("intervalMs")
                .asInt();
        awaitJson(
                "/peekaboot/api/insights/data?level=0",
                "data => data.count >= " + MIN_INSIGHTS_SAMPLES + " ? data : null",
                "insights level 0 never held the " + MIN_INSIGHTS_SAMPLES
                        + " samples required for a chart worth photographing",
                intervalMs * (MIN_INSIGHTS_SAMPLES + 1));
    }

    /**
     * Expands {@code tabId}'s masked-value group (see {@link #MASKED_GROUP_HEADER_SELECTOR})
     * before its screenshot, if that tab has one. A no-op for every tab but Environment
     * and Config.
     */
    private void expandMaskedGroupIfPresent(String tabId) {
        String headerSelector = MASKED_GROUP_HEADER_SELECTOR.get(tabId);
        if (headerSelector == null) {
            return;
        }
        page.click(headerSelector);
        page.waitForSelector(headerSelector + "[aria-expanded=\"true\"]");
    }

    /**
     * Captures the revealed counterpart of {@link #expandMaskedGroupIfPresent}'s masked
     * shot for Environment and Config - a no-op for every other tab. Clicks the "Show
     * secrets" control, waits for the one property this tool is permitted to reveal (see
     * {@link #REVEALED_FIXTURE_VALUE}) to actually render unmasked, shoots, then clicks
     * the control again and waits for the mask to return before this method returns - the
     * reveal flag is shared page-wide (see {@link #REVEAL_BUTTON_SELECTOR}'s doc comment),
     * so leaving it on would reveal Config's fixture too early if this tab is Environment,
     * or bleed into a later theme's masked screenshots otherwise.
     *
     * <p>This only ever reveals the {@code spring.datasource.password} fixture inside the
     * one group {@link #MASKED_GROUP_HEADER_SELECTOR} already scoped to - never
     * {@code systemProperties}/{@code systemEnvironment}, which that selector deliberately
     * excludes. See its doc comment for why, and {@code peekaboot-testing-app/README.md}'s
     * screenshot section before revealing any further group.
     */
    private void captureRevealedGroupIfPresent(Path outputDir, String tabId, String theme) {
        String buttonSelector = REVEAL_BUTTON_SELECTOR.get(tabId);
        if (buttonSelector == null) {
            return;
        }

        page.click(buttonSelector);
        waitForRevealedRowValue(tabId, REVEALED_FIXTURE_VALUE);
        shoot(outputDir, "dashboard-" + tabId + "-revealed-" + theme);

        page.click(buttonSelector);
        waitForRevealedRowValue(tabId, MASKED_VALUE);
    }

    /** Waits for the {@link #REVEALED_ROW_KEY} row inside {@link #REVEALED_ROW_CONTAINER_SELECTOR} to render {@code expected}. */
    private void waitForRevealedRowValue(String tabId, String expected) {
        dashboard.awaitKvValue(REVEALED_ROW_CONTAINER_SELECTOR.get(tabId), REVEALED_ROW_KEY.get(tabId), expected);
    }

    /**
     * The collapsed bar in its page and the bar's close-up, both from one page load: the website
     * zooms into the second, so its numbers must be the first's. The page is a 2x one so the
     * close-up stays sharp when the site scales it down; the full shot is taken at CSS scale to
     * stay at the viewport's size.
     */
    private void captureToolbar(Path outputDir, String theme) {
        newThemedPage(theme, 2);
        page.navigate(baseUrl + "/orders");
        awaitToolbarSettled();
        shoot(outputDir, "toolbar-collapsed-" + theme, null, ScreenshotScale.CSS);
        shoot(outputDir, "toolbar-bar-" + theme, toolbarBarClip(), ScreenshotScale.DEVICE);
    }

    /** The bar's own box, narrowed on the right to its last left-hand stat plus a margin. */
    private Clip toolbarBarClip() {
        List<?> box = (List<?>) toolbar.evaluate("""
                root => {
                    const bar = root.querySelector('.pk-toolbar').getBoundingClientRect();
                    const stats = root.querySelectorAll('#pk-metrics .pk-stat');
                    // renderPending puts "? spans" placeholders in the same classes, with this marker
                    if (root.querySelector('.pk-toolbar__pending') || stats.length === 0) return null;
                    return [bar.top, bar.height, stats[stats.length - 1].getBoundingClientRect().right];
                }
                """);
        if (box == null) {
            throw new IllegalStateException("The toolbar shows no trace stats, or only its pending '?' placeholders;"
                    + " the close-up would not show the request's numbers");
        }
        double top = ((Number) box.get(0)).doubleValue();
        double height = ((Number) box.get(1)).doubleValue();
        double right = ((Number) box.get(2)).doubleValue();
        return new Clip(0, top, right + BAR_CROP_MARGIN, height);
    }

    /** Peekaboot's error page for the always-failing /boom, with the bar for that request at its foot. */
    private void captureErrorPage(Path outputDir, String theme) {
        newThemedPage(theme);
        page.navigate(baseUrl + "/boom");
        page.waitForSelector(".pk-error");
        awaitToolbarSettled();
        shoot(outputDir, "error-page-" + theme);
    }

    private void awaitToolbarSettled() {
        page.waitForSelector("#peekaboot-toolbar-host");
        // The bar shows a "loading" placeholder in its metrics area while it fetches the
        // request's own trace insights; wait for that to resolve so the screenshot shows
        // the real duration/query/log metrics instead of a spinner.
        toolbar.waitForGone(".pk-toolbar__loading");
        // The bar's faces are registered with display: swap, so a shot taken before they land
        // publishes the system font to peekaboot.org.
        Fonts.awaitReady(page);
    }

    private void newThemedPage(String theme) {
        newThemedPage(theme, 1);
    }

    private void newThemedPage(String theme, double deviceScaleFactor) {
        if (page != null) {
            page.context().close();
        }
        usePage(pageAtScale(deviceScaleFactor));
        setStoredTheme(theme);
    }

    private void shoot(Path outputDir, String name) {
        shoot(outputDir, name, null, ScreenshotScale.DEVICE);
    }

    private void shoot(Path outputDir, String name, Clip clip, ScreenshotScale scale) {
        Page.ScreenshotOptions options = new Page.ScreenshotOptions()
                .setPath(outputDir.resolve(name + ".png"))
                // a tab panel fades in over 0.2s, and a shot taken inside that is half-transparent
                .setAnimations(ScreenshotAnimations.DISABLED)
                .setScale(scale)
                .setFullPage(false);
        if (clip != null) {
            options.setClip(clip);
        }
        // or what was clicked last shows its hover colour
        page.mouse().move(0, 0);
        page.screenshot(options);
    }

    /**
     * Gives the Traces tab a real mix to list - an ordinary request, a slow report, a
     * failing request, a request that hands work to an {@code @Async} task (listed as two
     * rows, the request and the task) and, last, the deliberately heavy N+1 /orders trace
     * that peekaboot.tracing.max-spans-per-trace exists to keep intact. Its traceId is read
     * off that response's own Server-Timing header, so {@link #flagshipTraceId} names the
     * real trace regardless of what else the dashboard's own tabs cause to be captured
     * afterward.
     */
    private void generateTraffic() {
        page.navigate(baseUrl + "/persons");
        page.navigate(baseUrl + "/api/orders/1/report");
        page.navigate(baseUrl + "/boom");
        asyncTraceId = triggerOrderEnrichment();
        // a cold JVM runs the first /orders far slower, and the flagship trace would be that outlier
        page.navigate(baseUrl + "/orders");
        flagshipTraceId = traceIdOf(page.navigate(baseUrl + "/orders"));
        // The id above is read the instant the response committed; the
        // /orders trace's ~80+ spans arrive at the store asynchronously afterward.
        awaitTrace(flagshipTraceId, ROOT_SPAN_EXPORTED);
        // the task outlives its request, so its span reaches the store after the request's
        awaitTrace(asyncTraceId, ASYNC_SPAN_CAPTURED);
    }
}
