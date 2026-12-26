package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.testingapp.ui.SqlStudioPage.EDITOR;
import static org.peekaboot.testingapp.ui.SqlStudioPage.EXPLAIN;
import static org.peekaboot.testingapp.ui.SqlStudioPage.FINDINGS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.LEGEND;
import static org.peekaboot.testingapp.ui.SqlStudioPage.RAW_PLAN;
import static org.peekaboot.testingapp.ui.SqlStudioPage.RESULT;
import static org.peekaboot.testingapp.ui.SqlStudioPage.STATUS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.STEPS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.SUMMARY;
import static org.peekaboot.testingapp.ui.SqlStudioPage.TIMINGS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.UNREAD;

import com.deque.html.axecore.playwright.AxeBuilder;
import com.deque.html.axecore.results.AxeResults;
import com.deque.html.axecore.results.CheckedNode;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.ColorScheme;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * How SQL Studio shows a plan, on answers the endpoint gave for two joins with real timings. No statement reaches the
 * application here, so its data sources stay free for {@link SqlStudioTabIT}. {@link SqlStudioPlansIT} goes all the
 * way to both databases.
 */
class SqlStudioPlanViewIT extends PlaywrightTestBase {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** What a screen reader adds to a button's name. */
    private static final String DESCRIPTION = "button => button.getAttribute('aria-describedby').split(' ')"
            + ".map(id => document.getElementById(id).textContent).join(' ').trim()";

    enum Recorded {
        POSTGRESQL,
        MYSQL,
        MYSQL_EMPTY_HASH,
        POSTGRESQL_PARALLEL,
        POSTGRESQL_PARALLEL_ESTIMATE;

        ObjectNode plan() {
            try {
                return (ObjectNode) JSON.readTree(new ClassPathResource(
                                "sql-studio/" + name().toLowerCase(Locale.ROOT).replace('_', '-') + "-plan.json")
                        .getContentAsString(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private SqlStudioPage studio;

    @BeforeEach
    void bindStudio() {
        studio = new SqlStudioPage(page);
    }

    // --- Findings --------------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL"})
    void theFindingsStandAboveTheTreeWithWarningsFirst(Recorded recorded) {
        ObjectNode plan = recorded.plan();
        List<String> texts = plan.path("findings")
                .valueStream()
                .map(finding -> finding.path("text").asString())
                .toList();
        long warnings = plan.path("findings")
                .valueStream()
                .filter(finding -> "WARNING".equals(finding.path("severity").asString()))
                .count();

        show(plan);

        assertThat(page.locator(FINDINGS + " .pk-plan-findings__text").allTextContents())
                .isEqualTo(texts);
        List<String> severities = page.locator(FINDINGS + " .pk-badge").allTextContents();
        assertThat(severities.subList(0, (int) warnings)).containsOnly("Warning");
        assertThat(severities.subList((int) warnings, severities.size())).containsOnly("Note");
        assertThat(page.locator(FINDINGS).last().boundingBox().y)
                .isLessThan(page.locator(STEPS).first().boundingBox().y);
        assertThat(page.textContent(SUMMARY))
                .startsWith(warnings + " warnings, " + (texts.size() - warnings) + " note");
        assertThat(page.textContent(STATUS))
                .startsWith("The plan is ready. " + warnings + " warnings, " + (texts.size() - warnings) + " note");
    }

    @ParameterizedTest
    @CsvSource({
        "POSTGRESQL, 0, 'Spilled to disk, Slowest step'",
        "POSTGRESQL, 8, 'Row estimate far off, Scan of a large table'",
        "POSTGRESQL, 9, ''",
        "MYSQL, 2, Temporary table",
        "MYSQL, 5, 'Scan discards most rows, Slowest step'",
        "MYSQL, 6, ''",
    })
    void aFindingIsMarkedInWordsOnItsStep(Recorded recorded, int step, String marks) {
        show(recorded.plan());

        assertThat(String.join(", ", stepOf(step).locator(".pk-badge").allTextContents()))
                .isEqualTo(marks);
    }

    @Test
    void aFindingsLinkMovesTheFocusToItsStep() {
        page.setViewportSize(1280, 500);
        show(Recorded.POSTGRESQL.plan());
        Locator finding = page.locator(FINDINGS).nth(3);
        Locator link = finding.locator("button");
        assertThat(link.textContent()).isEqualTo("Step 9: Seq Scan public.sale s");

        link.focus();
        page.keyboard().press("Enter");

        Locator step = stepOf(8);
        assertThat(step.evaluate("step => step === document.activeElement")).isEqualTo(true);
        assertThat(step.evaluate("step => { const box = step.getBoundingClientRect();"
                        + " return box.top >= 0 && box.bottom <= window.innerHeight; }"))
                .isEqualTo(true);
        assertThat(step.evaluate("step => getComputedStyle(step).outlineStyle")).isEqualTo("solid");
        assertThat(step.evaluate("step => step.getAttribute('aria-describedby').split(' ')"
                        + ".map(id => document.getElementById(id).textContent).join(' ')"))
                .asString()
                .contains("Returned 60,000 rows where 300 were expected.");
    }

    /** Two steps of this plan are a "Hash" and nothing more. */
    @Test
    void linksToDifferentStepsReadDifferently() {
        show(Recorded.POSTGRESQL.plan());

        assertThat(page.locator(FINDINGS + " button").allTextContents())
                .startsWith("Step 1: Sort", "Step 5: Hash", "Step 8: Hash");
        assertThat(stepOf(4).locator(".pk-plan__line").textContent()).startsWith("5. Hash");
        assertThat(stepOf(7).locator(".pk-plan__line").textContent()).startsWith("8. Hash");
    }

    @Test
    void aPlanWithoutFindingsSaysSo() {
        ObjectNode plan = Recorded.MYSQL.plan();
        plan.withArray("findings").removeAll();

        show(plan);

        assertThat(page.textContent(SUMMARY)).startsWith("No findings");
        assertThat(page.locator(FINDINGS).count()).isZero();
        assertThat(page.locator(STEPS).count()).isEqualTo(7);
    }

    // --- Tree ------------------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL"})
    void theIndentationFollowsTheDepth(Recorded recorded) {
        ObjectNode plan = recorded.plan();
        List<Integer> depths = new ArrayList<>();
        collectDepths(plan.path("root"), 0, depths);

        show(plan);

        assertThat(indents())
                .isEqualTo(depths.stream().map(depth -> depth * 16.0).toList());
        assertThat(page.locator(STEPS + " [role=rowheader] .pk-sr-only").allTextContents())
                .isEqualTo(depths.stream()
                        .map(depth -> "Level " + (depth + 1) + ", step ")
                        .toList());
    }

    @Test
    void estimatedAndActualRowsStandSideBySide() {
        show(Recorded.POSTGRESQL.plan());

        assertThat(headings())
                .containsExactly(
                        "Step", "Estimated rows", "Actual rows", "Loops", "Time (ms)", "Own time (ms)", "Cost");
        assertThat(figures(1)).containsExactly("265", "52,800", "1", "145.45", "8.42", "4,823.78");
        assertThat(page.textContent(SUMMARY)).contains("With real timings");
    }

    /** MySQL leaves estimates out on some steps. */
    @Test
    void aMissingEstimateIsADash() {
        show(Recorded.MYSQL.plan());

        assertThat(figures(0)).containsExactly("-", "3", "1", "96.35", "0.02", "-");
    }

    /** Three processes read the table side by side, each for as long as the figure says. */
    @Test
    void theLegendSaysHowParallelProcessesCount() {
        show(Recorded.POSTGRESQL_PARALLEL.plan());

        assertThat(figures(3)).containsExactly("2,226", "2,000", "3", "2.62", "2.62", "2,315.67");
        assertThat(page.textContent(LEGEND))
                .isEqualTo("Rows add up all loops of a step, and each parallel process counts as a loop."
                        + " Time is the elapsed time of all loops, so processes that work side by side count once."
                        + " It includes the steps below, own time does not."
                        + " Cost is the database’s estimate for one loop, the steps below included.");
    }

    /** The finding says 18,017 rows for all processes, the step has the 7,507 of one. */
    @Test
    void theLegendSaysThatAnEstimateIsForOneProcess() {
        show(Recorded.POSTGRESQL_PARALLEL_ESTIMATE.plan());

        assertThat(figures(1)).containsExactly("7,507", "2,315.67");
        assertThat(page.textContent(FINDINGS)).contains("keep 18,017.");
        assertThat(page.textContent(LEGEND))
                .isEqualTo("Rows and cost are the database’s estimates for one loop of a step,"
                        + " and for one process where several work in parallel. Cost includes the steps below.");
    }

    /** MySQL also gives no loop to a step that ran elsewhere in the plan. */
    @Test
    void aStepWithoutALoopSaysThatItDidNotRunHere() {
        show(Recorded.MYSQL_EMPTY_HASH.plan());

        assertThat(stepOf(1).locator(".pk-badge").allTextContents()).containsExactly("Did not run here");
        assertThat(page.locator(STEPS + " .pk-badge:text-is('Did not run here')")
                        .count())
                .isEqualTo(1);
        assertThat(figures(1)).startsWith("50,302", "0", "0");
        assertThat(page.textContent(LEGEND)).endsWith(" A step that did not run here has its estimate for one loop.");
    }

    @Test
    void withoutTimingsOnlyTheEstimatesHaveColumns() {
        show(Recorded.MYSQL.plan().put("timings", false));

        assertThat(headings()).containsExactly("Step", "Estimated rows", "Cost");
        assertThat(figures(5)).containsExactly("493,093", "49,894.05");
        assertThat(page.textContent(SUMMARY)).contains("Estimates only");
    }

    @Test
    void theFiguresFollowTheLocaleAndTheFocusStays() {
        show(Recorded.POSTGRESQL.plan());
        page.locator(FINDINGS + " button").first().click();

        page.evaluate("""
                () => {
                    const select = document.getElementById('locale-select');
                    select.value = 'de-DE';
                    select.dispatchEvent(new Event('change', {bubbles: true}));
                }
                """);
        page.waitForSelector(STEPS + ":has-text('52.800')");

        assertThat(figures(1)).containsExactly("265", "52.800", "1", "145,45", "8,42", "4.823,78");
        assertThat(stepOf(0).evaluate("step => step === document.activeElement"))
                .isEqualTo(true);
    }

    @Test
    void aLongConditionOpensOnRequest() {
        ObjectNode plan = Recorded.MYSQL.plan();
        String condition = "s.id in (" + "12345, ".repeat(400) + "0)";
        ((ObjectNode) plan.path("root")).put("condition", condition);
        show(plan);
        Locator shown = stepOf(0).locator(".pk-plan__condition");
        assertThat(shown.textContent()).hasSizeLessThan(300).startsWith("s.id in (12345");

        shown.locator("button").click();

        assertThat(shown.textContent()).contains(condition);
    }

    // --- Raw plan --------------------------------------------------------------------------

    @Test
    void theRawPlanOpensOnRequest() {
        ObjectNode plan = Recorded.MYSQL.plan();
        show(plan);
        Locator toggle = rawPlanToggle();
        assertThat(page.isVisible(RAW_PLAN)).isFalse();

        toggle.click();
        assertThat(toggle.getAttribute("aria-expanded")).isEqualTo("true");
        assertThat(page.isVisible(RAW_PLAN)).isTrue();
        assertThat(page.textContent(RAW_PLAN)).isEqualTo(plan.path("raw").asString());

        toggle.click();
        assertThat(page.isVisible(RAW_PLAN)).isFalse();
    }

    @Test
    void aPlanWithoutATreeKeepsItsSourceWhenTheSelectMoves() {
        explain(textOnly(false));
        studio.selectSource(SqlStudioPage.ORDERS);

        assertThat(page.textContent(SUMMARY)).startsWith("Not run, on inventoryDataSource");
        assertThat(page.locator(UNREAD).count()).as("nobody reads H2's plans").isZero();
    }

    @Test
    void aPlanThatCouldNotBeReadSaysSo() {
        serveSources("POSTGRESQL", "TREE", true);

        explain(textOnly(true));

        assertThat(page.textContent(SUMMARY)).startsWith("With real timings on inventoryDataSource");
        assertThat(page.textContent(UNREAD))
                .isEqualTo("Peekaboot cannot read the steps of this plan, so here it is as the database wrote it.");
        assertThat(page.textContent(STATUS)).isEqualTo("The plan is ready. " + page.textContent(UNREAD));
        assertThat(page.textContent(RAW_PLAN)).isEqualTo("no plan");
    }

    // Reading the clipboard back needs the clipboard-read permission, which only Chromium has.
    @Tag("chromium-only")
    @Test
    void theRawPlanIsCopied() {
        page.context().grantPermissions(List.of("clipboard-read", "clipboard-write"));
        ObjectNode plan = Recorded.POSTGRESQL.plan();
        show(plan);

        page.click(SUMMARY + " .pk-copy");
        page.waitForSelector(SUMMARY + " .pk-copy--copied");

        assertThat(page.evaluate("() => navigator.clipboard.readText()"))
                .isEqualTo(plan.path("raw").asString());
    }

    // --- Looks and access ------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"375, POSTGRESQL", "375, MYSQL", "800, POSTGRESQL", "1280, POSTGRESQL"})
    void aDeepPlanWithLongConditionsStaysInsideThePage(int width, Recorded recorded) {
        page.setViewportSize(width, 812);
        ObjectNode plan = recorded.plan();
        JsonNode bottom = plan.path("root");
        String unbroken = "x".repeat(150);
        for (int id = 100; id < 130; id++) {
            ObjectNode above = ((ObjectNode) plan.path("root").deepCopy())
                    .put("id", id)
                    .put("target", "public." + unbroken)
                    .put("condition", "(" + unbroken + " = 5)");
            above.withArray("children").removeAll().add(bottom);
            bottom = above;
        }
        plan.set("root", bottom);

        show(plan);

        assertThat(studio.pageOverflow()).isZero();
        assertThat(indents().subList(0, 31))
                .as("every level of the chain stands to the right of the one above")
                .isSorted()
                .doesNotHaveDuplicates();
        assertThat(((Number) page.evaluate("""
                        steps => Math.min(...[...document.querySelectorAll(steps + ' .pk-plan__what')]
                            .map(what => what.getBoundingClientRect().width))""", STEPS)).doubleValue())
                .as("room for the text of the deepest step")
                .isGreaterThan(150);
    }

    /** On a phone the headings are gone, so every figure names itself. */
    @Test
    void onAPhoneEveryFigureKeepsItsName() {
        page.setViewportSize(375, 812);

        show(Recorded.POSTGRESQL.plan());

        assertThat(page.isVisible(RESULT + " [role=columnheader]")).isFalse();
        assertThat(stepOf(1)
                        .evaluate("step => [...step.querySelectorAll('[role=cell]')]"
                                + ".map(cell => getComputedStyle(cell, '::before').content)"))
                .isEqualTo(List.of(
                        "\"Estimated rows\"",
                        "\"Actual rows\"",
                        "\"Loops\"",
                        "\"Time (ms)\"",
                        "\"Own time (ms)\"",
                        "\"Cost\""));
    }

    @Test
    void thePlansTextIsNeverMarkup() {
        String markup = "<img src=x>";
        ObjectNode plan = Recorded.MYSQL.plan();
        ((ObjectNode) plan.path("root"))
                .put("operation", markup)
                .put("target", markup)
                .put("condition", markup);
        ((ObjectNode) plan.path("findings").path(0)).put("text", markup).put("nodeId", 0);

        show(plan.put("raw", markup));

        assertThat(page.locator(RESULT + " img").count()).isZero();
        assertThat(stepOf(0).textContent()).contains(markup + " " + markup);
        assertThat(page.textContent(RAW_PLAN)).isEqualTo(markup);
    }

    @Test
    void theIndentationSurvivesAPolicyWithoutInlineStyles() {
        collectPolicyViolations();
        serveWithCsp("**/peekaboot/ui/dashboard/index.html", "style-src 'self'");

        show(Recorded.MYSQL.plan());

        assertThat(indents()).containsExactly(0.0, 16.0, 32.0, 48.0, 64.0, 80.0, 64.0);
        assertThat(policyViolations()).isEmpty();
        page.evaluate("() => document.body.setAttribute('style', 'width: 99px')");
        page.waitForFunction("() => window.__policyViolations.length > 0");
    }

    @ParameterizedTest
    @CsvSource({"LIGHT, 1280", "DARK, 1280", "LIGHT, 375", "DARK, 375"})
    void aPlanIsAccessible(ColorScheme scheme, int width) {
        emulateOsColorScheme(scheme);
        page.setViewportSize(width, 812);
        for (Recorded recorded : List.of(Recorded.POSTGRESQL, Recorded.MYSQL)) {
            show(recorded.plan());
            rawPlanToggle().click();

            AxeResults results = new AxeBuilder(page)
                    .include(RESULT)
                    .withTags(List.of("wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"))
                    .analyze();
            // text on a gradient is left undecided, which would hide a contrast that is too low
            assertThat(Stream.concat(results.getViolations().stream(), results.getIncomplete().stream()))
                    .extracting(rule -> Map.of(
                            rule.getId(),
                            rule.getNodes().stream().map(CheckedNode::getHtml).toList()))
                    .as(recorded.name())
                    .isEmpty();
        }
    }

    // --- Which buttons are on offer ----------------------------------------------------------

    @Test
    void aDatabaseWithoutAnExplainSaysSo() {
        serveSources("ORACLE", "NONE", false);
        openStudio();
        page.fill(EDITOR, "select 1 from dual");

        assertThat(page.isDisabled(EXPLAIN)).isTrue();
        assertThat(page.isVisible(TIMINGS)).isFalse();
        assertThat(page.locator(EXPLAIN).evaluate(DESCRIPTION)).isEqualTo("Explain is not available for Oracle.");
    }

    @Test
    void realTimingsAreOffForAChangeAndSayWhy() {
        serveSources("POSTGRESQL", "TREE", true);
        openStudio();

        page.fill(EDITOR, "delete from person");
        assertThat(page.isEnabled(EXPLAIN)).isTrue();
        assertThat(page.isDisabled(TIMINGS)).isTrue();
        assertThat(page.locator(TIMINGS).evaluate(DESCRIPTION))
                .isEqualTo("Real timings run the statement, so they need a SELECT or WITH statement.");

        page.fill(EDITOR, "select 1");
        assertThat(page.isEnabled(TIMINGS)).isTrue();
        assertThat(page.locator(TIMINGS).evaluate(DESCRIPTION))
                .isEqualTo("Explain with real timings runs the statement.");
    }

    private void openStudio() {
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
    }

    /** Opens the tab and explains a statement with {@code plan} as the endpoint's answer. */
    private void show(ObjectNode plan) {
        explain(plan);
        page.waitForSelector(STEPS);
    }

    private void explain(ObjectNode plan) {
        page.route(
                "**/peekaboot/api/sql-studio/explain",
                route -> route.fulfill(new Route.FulfillOptions()
                        .setContentType("application/json")
                        .setBody(plan.toString())));
        openStudio();
        studio.explain(EXPLAIN, "select 1");
    }

    private static ObjectNode textOnly(boolean timings) {
        ObjectNode plan =
                Recorded.MYSQL.plan().putNull("root").put("raw", "no plan").put("timings", timings);
        plan.withArray("findings").removeAll();
        return plan;
    }

    private void serveSources(String product, String explain, boolean timings) {
        serveJsonRewrittenBy(
                "**/peekaboot/api/sql-studio/data-sources",
                sources -> sources.withArray("dataSources")
                        .forEach(source -> ((ObjectNode) source)
                                .put("product", product)
                                .put("explain", explain)
                                .put("timings", timings)
                                .put("explainsChanges", timings)));
    }

    private Locator rawPlanToggle() {
        return page.getByText("Raw plan", new Page.GetByTextOptions().setExact(true));
    }

    private Locator stepOf(int id) {
        return page.locator(STEPS + "[data-step='" + id + "']");
    }

    private List<String> headings() {
        return page.locator(RESULT + " [role=columnheader]").allTextContents();
    }

    private List<String> figures(int step) {
        return stepOf(step).locator("[role=cell]").allTextContents();
    }

    /** How far each step's text starts to the right of the root's, in CSS pixels. */
    private List<Double> indents() {
        List<?> lefts = (List<?>) page.evaluate(
                "steps => [...document.querySelectorAll(steps + ' .pk-plan__what')]"
                        + ".map(what => what.getBoundingClientRect().left)",
                STEPS);
        double root = ((Number) lefts.getFirst()).doubleValue();
        return IntStream.range(0, lefts.size())
                .mapToObj(row -> Math.round((((Number) lefts.get(row)).doubleValue() - root) * 100) / 100.0)
                .toList();
    }

    private static void collectDepths(JsonNode step, int depth, List<Integer> depths) {
        depths.add(depth);
        step.path("children").forEach(child -> collectDepths(child, depth + 1, depths));
    }
}
