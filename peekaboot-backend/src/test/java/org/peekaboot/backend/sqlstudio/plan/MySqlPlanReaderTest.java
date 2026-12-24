package org.peekaboot.backend.sqlstudio.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.peekaboot.backend.sqlstudio.plan.RecordedPlans.root;
import static org.peekaboot.backend.sqlstudio.plan.RecordedPlans.stepOf;
import static org.peekaboot.backend.sqlstudio.plan.RecordedPlans.steps;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The plans were recorded on MySQL 9.7.4 and 8.4.13, whose JSON differs. The ones that ran the statement are named
 * analyze.
 */
class MySqlPlanReaderTest {

    /** 9.7 wraps the steps in {@code query_plan}, 8.4 does not. */
    @ParameterizedTest
    @CsvSource({"mysql97-fullscan-analyze, 35.8001, 7.988", "mysql84-fullscan-analyze, 32.1626, 7.0098"})
    void aFullScanThatDiscardsMostRowsIsFound(String name, double timeMs, double ownTimeMs) {
        StatementPlan plan = read(name);

        PlanNode filter = root(plan);
        assertThat(filter.operation()).isEqualTo("Filter");
        assertThat(filter.condition()).isEqualTo("(big.amount = 5)");
        assertThat(filter.actualRows()).isEqualTo(200);
        assertThat(filter.loops()).isEqualTo(1);
        assertThat(filter.cost()).isEqualTo(20_143.15);
        assertThat(rounded(filter.timeMs())).isEqualTo(timeMs);
        assertThat(rounded(filter.ownTimeMs())).isEqualTo(ownTimeMs);
        PlanNode scan = filter.children().getFirst();
        assertThat(scan.operation()).isEqualTo("Table scan");
        assertThat(scan.target()).isEqualTo("spike.big");
        assertThat(scan.condition()).isNull();
        assertThat(scan.estimatedRows()).isEqualTo(199_909);
        assertThat(scan.fullScan()).isEqualTo(new FullScan(200_000.0, null, 200.0, null));
        assertThat(scan.ownTimeMs()).isEqualTo(scan.timeMs());
        assertThat(plan.timings()).isTrue();
        assertThat(plan.raw()).isEqualTo(recorded(name));
        assertThat(plan.findings())
                .extracting(Finding::type, Finding::nodeId)
                .containsExactly(
                        tuple(FindingType.DISCARDING_SCAN, scan.id()), tuple(FindingType.SLOWEST_STEP, scan.id()));
    }

    /** MySQL guesses that a condition without an index keeps a tenth, which is just what the finding looks for. */
    @ParameterizedTest
    @ValueSource(strings = {"mysql97-fullscan-estimate", "mysql84-fullscan-estimate"})
    void anEstimateDoesNotSayWhatAConditionKeeps(String name) {
        StatementPlan plan = read(name);

        PlanNode scan = root(plan).children().getFirst();
        assertThat(scan.loops()).isNull();
        assertThat(scan.actualRows()).isNull();
        assertThat(scan.timeMs()).isNull();
        assertThat(scan.ownTimeMs()).isNull();
        assertThat(scan.fullScan()).isEqualTo(new FullScan(199_909.0, 199_909.0, null, null));
        assertThat(plan.timings()).isFalse();
        assertThat(plan.findings()).extracting(Finding::type).containsExactly(FindingType.LARGE_SCAN);
    }

    /** MySQL leaves the estimates of these steps out. */
    @Test
    void aStepWithoutEstimatesIsRead() {
        StatementPlan plan = read("group-by-estimate");

        assertThat(steps(root(plan)))
                .extracting(PlanNode::operation, PlanNode::target, PlanNode::estimatedRows)
                .containsExactly(
                        tuple("Limit: 5 row(s)", null, null),
                        tuple("Sort", null, null),
                        tuple("Table scan", "<temporary>", null),
                        tuple("Aggregate using temporary table", null, null),
                        tuple("Table scan", "spike.big", 200_355.0));
        assertThat(plan.findings())
                .extracting(Finding::type, Finding::nodeId)
                .containsExactly(tuple(FindingType.TEMPORARY_TABLE, 3), tuple(FindingType.LARGE_SCAN, 4));
    }

    /** MySQL shows them with the input, and a subquery in the select list is none. */
    @ParameterizedTest
    @CsvSource({
        "group-by-estimate, 200355",
        "group-by-analyze, 200000",
        "distinct-estimate, 200355",
        "hidden-in-group-analyze, 100",
        "group-by-derived-estimate, 2000",
        "group-by-lateral-estimate, 180000",
        "group-by-lateral-analyze, 198000",
        "group-by-few-rows-estimate, 100",
        "group-by-for-each-distinct-estimate, 9000",
        "page-column-estimate, 450"
    })
    void theRowsATemporaryTableCollectsAreCountedOverAllLoops(String name, long expected) {
        Bounds collected = collectedRowsIn(read(name));

        assertThat(collected.known()).isTrue();
        assertThat(Math.round(collected.atLeast())).isEqualTo(expected);
    }

    /**
     * A limit may stop the step, a condition or a CASE may skip its subquery. MySQL fills a derived table again for
     * each row where it uses a column of that row, and does not say so.
     */
    @ParameterizedTest
    @CsvSource({
        "distinct-limit-small-estimate, 0, 100, ",
        "distinct-limit-index-estimate, 0, 100, ",
        "distinct-limit-estimate, 0, 2000, NOTE",
        "limit-lookup-condition-estimate, 0, 450, ",
        "group-by-subquery-estimate, 0, 66660, NOTE",
        "group-by-in-a-case-estimate, 0, 3600, NOTE",
        "distinct-in-a-subquery-estimate, 450, 225000, NOTE",
        "distinct-in-a-lateral-estimate, 450, 225000, NOTE",
        "group-by-in-a-subquery-estimate, 10, 1998390, NOTE",
        "group-by-in-a-lookup-estimate, 0, 120307202, NOTE",
        "group-by-in-a-hash-join-estimate, 0, , NOTE",
        "distinct-in-a-sum-estimate, 0, , NOTE",
        "distinct-subquery-limit-estimate, 0, , NOTE",
        "group-by-lateral-group-estimate, 0, , NOTE"
    })
    void aTemporaryTableHasLimitsWhereThePlanDoesNotTellItsRows(
            String name, long atLeast, @Nullable Long atMost, @Nullable Severity expected) {
        StatementPlan plan = read(name);

        Bounds collected = collectedRowsIn(plan);
        assertThat(Math.round(collected.atLeast())).isEqualTo(atLeast);
        assertThat(collected.atMost() == null ? null : Long.valueOf(Math.round(collected.atMost())))
                .isEqualTo(atMost);
        assertThat(plan.findings())
                .filteredOn(finding -> finding.type() == FindingType.TEMPORARY_TABLE)
                .extracting(Finding::severity)
                .isEqualTo(expected == null ? List.of() : List.of(expected));
    }

    /**
     * MySQL guesses how much of an index gives the rows a limit asks for, whatever the conditions then drop. It writes a
     * fixed 2 rows for a recursive table or a JSON_TABLE.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "page-condition-estimate",
                "page-indexed-and-subquery-estimate",
                "page-indexed-and-exists-estimate",
                "limit-index-condition-estimate",
                "page-two-conditions-estimate",
                "page-exists-estimate",
                "page-lateral-estimate",
                "page-offset-estimate",
                "page-group-estimate",
                "page-filtered-column-estimate",
                "distinct-page-estimate",
                "recursive-lateral-estimate",
                "json-table-column-estimate"
            })
    void aTemporaryTableIsANoteWhereAnEstimateIsNone(String name) {
        StatementPlan plan = read(name);

        assertThat(collectedRowsIn(plan)).isEqualTo(Bounds.UNKNOWN);
        assertThat(plan.findings())
                .filteredOn(finding -> finding.type() == FindingType.TEMPORARY_TABLE)
                .extracting(Finding::severity)
                .containsExactly(Severity.NOTE);
    }

    @Test
    void aTemporaryTableCountsItsOwnRowsWhereItsInputHasNoEstimate() {
        String plan = """
                {"operation": "Temporary table with deduplication", "access_type": "materialize", "temp_table": true,
                 "deduplication": true, "estimated_rows": 1500, "inputs": [
                   {"operation": "Table scan on t", "table_name": "t", "schema_name": "s", "access_type": "table"}]}""";

        assertThat(root(MySqlPlanReader.read(plan, "select distinct a from t", false))
                        .collectedRows())
                .isEqualTo(Bounds.exactly(1_500));
    }

    /** Some are too small for a finding, so the finding does not show that they are told apart. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "group-by-index-analyze",
                "union-analyze",
                "union-distinct-estimate",
                "derived-group-estimate",
                "system-group-estimate",
                "buffered-result-estimate",
                "window-latest-analyze",
                "mysql84-fullscan-analyze"
            })
    void aTemporaryTableNoIndexCouldReplaceIsNone(String name) {
        assertThat(steps(root(read(name)))).allSatisfy(step -> {
            assertThat(step.traits()).doesNotContain(PlanTrait.TEMPORARY_TABLE);
            assertThat(step.collectedRows()).isNull();
        });
    }

    @Test
    void aLookupSaysWhatItLooksUp() {
        PlanNode join = root(read("index-join-analyze"));

        assertThat(join.operation()).isEqualTo("Nested loop inner join");
        assertThat(steps(join).skip(2))
                .extracting(PlanNode::operation, PlanNode::target, PlanNode::condition)
                .containsExactly(
                        tuple("Index range scan", "spike.small s using PRIMARY", "(id < 4)"),
                        tuple("Index lookup", "spike.big b using fk_small", "small_id = s.id"));
    }

    /** MySQL gives the average of the loops for all three. */
    @Test
    void loopsAddUp() {
        PlanNode lookup = root(read("index-join-analyze")).children().getLast();

        assertThat(lookup.loops()).isEqualTo(3);
        assertThat(lookup.actualRows()).isEqualTo(6_000);
        assertThat(rounded(lookup.estimatedRows())).isEqualTo(5_951.1387);
        assertThat(rounded(lookup.timeMs())).isEqualTo(11.0071);
    }

    /** Its hash was empty, so nobody asked it for a row. */
    @Test
    void aStepThatNeverRanHasNoLoops() {
        PlanNode probe = root(read("empty-hash-analyze")).children().getFirst();

        assertThat(probe.loops()).isZero();
        assertThat(probe.actualRows()).isZero();
        assertThat(probe.timeMs()).isZero();
        assertThat(probe.estimatedRows()).isEqualTo(50_302);
    }

    @Test
    void aScanUnderALimitIsNotExpectedToReadTheWholeTable() {
        PlanNode scan = root(read("limit-estimate")).children().getFirst();

        assertThat(scan.fullScan()).isEqualTo(new FullScan(null, 200_355.0, 200_355.0, null));
        assertThat(scan.traits()).containsExactly(PlanTrait.MAY_STOP_EARLY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"nested-loop-estimate", "nested-loop-analyze", "correlated-estimate", "correlated-analyze"})
    void aScanRunForEachRowIsFound(String name) {
        StatementPlan plan = read(name);

        PlanNode scan = steps(root(plan))
                .filter(step -> "spike.small s".equals(step.target()))
                .findFirst()
                .orElseThrow();
        assertThat(Objects.requireNonNull(scan.fullScan()).passes()).isEqualTo(2_000);
        assertThat(plan.findings())
                .extracting(Finding::type, Finding::nodeId)
                .contains(tuple(FindingType.REPEATED_SCAN, scan.id()));
    }

    @Test
    void aScanInALateralTableNamesItsPasses() {
        assertThat(read("lateral-count-analyze").findings())
                .extracting(Finding::text)
                .first()
                .asString()
                .startsWith("Read 5,000,000 rows of spike.orders o in 100 passes and kept 510.");
    }

    @ParameterizedTest
    @CsvSource({
        "DISCARDING_SCAN, fullscan-analyze",
        "DISCARDING_SCAN, lateral-count-analyze",
        "LARGE_SCAN, fullscan-estimate",
        "LARGE_SCAN, sort-limit-estimate",
        "LARGE_SCAN, sort-analyze",
        "LARGE_SCAN, count-limit-estimate",
        "LARGE_SCAN, hash-limit-estimate",
        "REPEATED_SCAN, nested-loop-estimate",
        "REPEATED_SCAN, select-list-estimate",
        "REPEATED_SCAN, notifications-estimate",
        "REPEATED_SCAN, correlated-analyze",
        "REPEATED_SCAN, loop-in-a-subquery-estimate",
        "REPEATED_SCAN, large-table-limit-estimate",
        "REPEATED_SCAN, large-table-lookup-estimate",
        "UNCONDITIONED_JOIN, cross-join-estimate",
        "UNCONDITIONED_JOIN, cross-join-analyze",
        "UNCONDITIONED_JOIN, cross-join-bounds-analyze",
        "UNCONDITIONED_JOIN, cross-join-limit-analyze",
        "UNCONDITIONED_JOIN, cross-join-one-filter-analyze",
        "UNCONDITIONED_JOIN, cross-join-beside-a-join-analyze",
        "UNCONDITIONED_JOIN, cross-join-index-estimate",
        "UNCONDITIONED_JOIN, cross-join-index-analyze",
        "TEMPORARY_TABLE, group-by-estimate",
        "TEMPORARY_TABLE, group-by-analyze",
        "TEMPORARY_TABLE, distinct-estimate",
        "ESTIMATE_OFF, stale-statistics-analyze",
        "ESTIMATE_OFF, range-limit-analyze",
        "SLOWEST_STEP, fullscan-analyze"
    })
    void aProblemIsFound(FindingType type, String name) {
        assertThat(read(name).findings()).extracting(Finding::type).contains(type);
    }

    @ParameterizedTest
    @CsvSource({
        "DISCARDING_SCAN, fullscan-estimate",
        "DISCARDING_SCAN, sort-analyze",
        "DISCARDING_SCAN, limit-analyze",
        "DISCARDING_SCAN, index-join-analyze",
        "LARGE_SCAN, limit-estimate",
        "LARGE_SCAN, large-table-limit-estimate",
        "LARGE_SCAN, first-match-loop-estimate",
        "LARGE_SCAN, group-by-index-analyze",
        "LARGE_SCAN, performance-schema-analyze",
        "REPEATED_SCAN, cross-join-estimate",
        "REPEATED_SCAN, short-circuit-estimate",
        "REPEATED_SCAN, filtered-outer-estimate",
        "REPEATED_SCAN, select-list-limit-estimate",
        "REPEATED_SCAN, either-condition-estimate",
        "REPEATED_SCAN, skipped-condition-estimate",
        "REPEATED_SCAN, skipped-column-estimate",
        "REPEATED_SCAN, nested-loop-limit-estimate",
        "REPEATED_SCAN, derived-inside-a-loop-estimate",
        "REPEATED_SCAN, subquery-once-estimate",
        "REPEATED_SCAN, three-rows-repeated-analyze",
        "REPEATED_SCAN, tiny-table-limit-estimate",
        "REPEATED_SCAN, tiny-table-lookup-estimate",
        "REPEATED_SCAN, tiny-table-condition-estimate",
        "REPEATED_SCAN, tiny-table-lateral-estimate",
        "REPEATED_SCAN, tiny-table-whole-estimate",
        "REPEATED_SCAN, not-in-analyze",
        "UNCONDITIONED_JOIN, index-join-analyze",
        "UNCONDITIONED_JOIN, unequal-join-estimate",
        "UNCONDITIONED_JOIN, unequal-join-analyze",
        "UNCONDITIONED_JOIN, quoted-join-estimate",
        "UNCONDITIONED_JOIN, quoted-join-analyze",
        "UNCONDITIONED_JOIN, same-constant-analyze",
        "UNCONDITIONED_JOIN, mysql84-same-constant-analyze",
        "UNCONDITIONED_JOIN, datetime-constant-analyze",
        "UNCONDITIONED_JOIN, computed-constant-analyze",
        "UNCONDITIONED_JOIN, last-day-constant-analyze",
        "UNCONDITIONED_JOIN, constant-row-analyze",
        "UNCONDITIONED_JOIN, decimal-constant-analyze",
        "UNCONDITIONED_JOIN, mysql84-decimal-constant-analyze",
        "UNCONDITIONED_JOIN, single-row-join-estimate",
        "UNCONDITIONED_JOIN, single-row-join-analyze",
        "UNCONDITIONED_JOIN, joined-by-a-third-table-analyze",
        "UNCONDITIONED_JOIN, weedout-analyze",
        "UNCONDITIONED_JOIN, exists-unequal-estimate",
        "UNCONDITIONED_JOIN, exists-unequal-analyze",
        "UNCONDITIONED_JOIN, lateral-estimate",
        "UNCONDITIONED_JOIN, lateral-analyze",
        "UNCONDITIONED_JOIN, json-table-estimate",
        "UNCONDITIONED_JOIN, json-table-analyze",
        "UNCONDITIONED_JOIN, joined-by-a-subquery-analyze",
        "UNCONDITIONED_JOIN, one-row-first-analyze",
        "UNCONDITIONED_JOIN, one-row-found-analyze",
        "UNCONDITIONED_JOIN, one-side-condition-analyze",
        "TEMPORARY_TABLE, hidden-in-group-analyze",
        "ESTIMATE_OFF, fullscan-analyze",
        "ESTIMATE_OFF, limit-analyze",
        "ESTIMATE_OFF, limit-filtered-analyze",
        "ESTIMATE_OFF, union-analyze",
        "ESTIMATE_OFF, first-match-analyze",
        "ESTIMATE_OFF, empty-hash-analyze",
        "ESTIMATE_OFF, skewed-lookup-analyze",
        "ESTIMATE_OFF, index-condition-analyze",
        "ESTIMATE_OFF, performance-schema-analyze",
        "ESTIMATE_OFF, cte-twice-analyze",
        "ESTIMATE_OFF, recursive-analyze",
        "ESTIMATE_OFF, window-first-rows-analyze",
        "ESTIMATE_OFF, window-latest-analyze",
        "ESTIMATE_OFF, order-by-subquery-analyze",
        "ESTIMATE_OFF, weedout-analyze",
        "ESTIMATE_OFF, hash-join-analyze",
        "ESTIMATE_OFF, index-intersection-analyze",
        "ESTIMATE_OFF, page-indexed-condition-analyze",
        "ESTIMATE_OFF, mysql84-page-indexed-condition-analyze",
        "ESTIMATE_OFF, page-latest-analyze",
        "ESTIMATE_OFF, page-join-analyze"
    })
    void anEverydayPlanHasNoSuchProblem(FindingType type, String name) {
        assertThat(read(name).findings()).extracting(Finding::type).doesNotContain(type);
    }

    /** The steps above it are as wrong. */
    @Test
    void aWrongEstimateIsReportedWhereItStarts() {
        StatementPlan plan = read("stale-statistics-analyze");

        assertThat(plan.findings())
                .filteredOn(finding -> finding.type() == FindingType.ESTIMATE_OFF)
                .extracting(finding -> stepOf(finding, plan).target())
                .containsExactly("spike.grown g");
    }

    /** The plan is not that of the whole statement, and MySQL's own text of it shows only the value. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
                    planned-derived-analyze | select o.id, round(100 * o.amount / t.s, 2) pct from orders o \
                    cross join (select sum(amount) s from orders) t where o.customer_id = 5
                    planned-cte-analyze | with t as (select sum(amount) s from orders) \
                    select o.id, round(100 * o.amount / t.s, 2) pct from orders o cross join t where o.customer_id = 5
                    planned-top-row-analyze | select i.* from (select id from orders order by note desc, id limit 1) o \
                    join items i on i.order_id = o.id
                    """)
    void nothingIsBlamedWhereMySqlRanATableWhilePlanning(String name, String sql) {
        assertThat(MySqlPlanReader.read(recorded(name), sql, true).findings())
                .extracting(Finding::type)
                .doesNotContain(FindingType.SLOWEST_STEP);
    }

    /** The plan says that its steps are printed elsewhere, and they are not. */
    @Test
    void nothingIsBlamedWhereATablesStepsAreMissing() {
        assertThat(read("planned-from-a-cte-analyze").findings())
                .extracting(Finding::type)
                .doesNotContain(FindingType.SLOWEST_STEP);
    }

    /** A step without a loop may have run elsewhere in the plan, or before it, and this note is all that says so. */
    @Test
    void aStepWhosePlanIsPrintedElsewhereKeepsTheNote() {
        assertThat(root(read("planned-from-a-cte-analyze")).children())
                .extracting(PlanNode::operation)
                .containsExactly("Materialize CTE m if needed (query plan printed elsewhere)");
    }

    /** MySQL hangs a subquery below one step and may count its time in another, or in none. */
    @ParameterizedTest
    @CsvSource({
        "select-list-analyze, Index lookup, spike.big b using fk_small",
        "mysql84-select-list-analyze, Index lookup, spike.big b using fk_small",
        "derived-select-list-analyze, Index lookup, spike.big b using fk_small",
        "order-by-subquery-analyze, Index lookup, spike.big b using fk_small",
        "aggregated-subquery-analyze, Index lookup, spike.big b using fk_small",
        "subquery-once-analyze, Table scan, spike.big",
        "cte-twice-analyze, Table scan, spike.big",
        "group-by-analyze, Aggregate using temporary table, "
    })
    void theSlowestStepIsBlamed(String name, String operation, @Nullable String target) {
        StatementPlan plan = read(name);

        Finding slowest = plan.findings().getLast();
        assertThat(slowest.type()).isEqualTo(FindingType.SLOWEST_STEP);
        assertThat(stepOf(slowest, plan))
                .extracting(PlanNode::operation, PlanNode::target)
                .containsExactly(operation, target);
    }

    /** Where MySQL runs a subquery it does not show, or shows it with a step that did not run it. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "having-subquery-analyze",
                "planned-subquery-analyze",
                "planned-subquery-that-fits-analyze",
                "subquery-in-lookup-analyze",
                "hidden-in-stream-analyze",
                "hidden-in-group-analyze"
            })
    void noStepHasATimeOfItsOwnWhereOneCannotBeTold(String name) {
        assertThat(steps(root(read(name))).map(PlanNode::ownTimeMs)).containsOnlyNulls();
    }

    /** All of it is over too soon for a finding. */
    @Test
    void theTimeOfASubqueryRunOnceIsWhereItReads() {
        assertThat(steps(root(read("not-in-analyze")))
                        .max(Comparator.comparingDouble(step -> Objects.requireNonNull(step.ownTimeMs()))))
                .get()
                .extracting(PlanNode::operation, PlanNode::target)
                .containsExactly("Covering index scan", "spike.orders b using k_ca");
    }

    /** MySQL computes the select list after the step it shows it with, but before the step above that. */
    @Test
    void theTimeOfASelectListAddsToItsStep() {
        List<PlanNode> steps = steps(root(read("derived-select-list-analyze"))).toList();

        assertThat(steps.subList(2, 6))
                .extracting(PlanNode::operation, step -> rounded(step.timeMs()), step -> rounded(step.ownTimeMs()))
                .containsExactly(
                        tuple("Materialize", 74.8288, 0.1695),
                        tuple("Limit: 50 row(s)", 74.6594, 0.0127),
                        tuple("Covering index scan", 0.0345, 0.0345),
                        tuple("Aggregate", 74.6122, 0.1004));
    }

    /** Also where MySQL counts a subquery's time in two steps. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "aggregated-subquery-analyze",
                "correlated-analyze",
                "cte-twice-analyze",
                "derived-select-list-analyze",
                "having-subquery-analyze",
                "hidden-in-group-analyze",
                "hidden-in-stream-analyze",
                "lateral-count-analyze",
                "order-by-subquery-analyze",
                "planned-subquery-analyze",
                "planned-subquery-that-fits-analyze",
                "select-list-analyze",
                "mysql84-select-list-analyze",
                "subquery-in-lookup-analyze",
                "subquery-once-analyze",
                "window-latest-analyze",
                "mysql84-fullscan-analyze"
            })
    void noStepTakesLongerThanTheStatement(String name) {
        PlanNode root = root(read(name));

        assertThat(root.timeMs()).isPositive();
        assertThat(steps(root).map(PlanNode::timeMs).filter(Objects::nonNull))
                .allSatisfy(time -> assertThat(time).isLessThanOrEqualTo(root.timeMs()));
    }

    /** The subquery took 13 ms, the rest of the plan 0.02 ms. */
    @Test
    void theTimeOfASubqueryRunWhilePlanningIsUnknown() {
        assertThat(steps(root(read("planned-subquery-analyze"))).map(PlanNode::timeMs))
                .containsNull()
                .doesNotContain(0.0);
    }

    /** The own times are the whole time once more, so none is counted twice and none is lost. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "fullscan-analyze",
                "index-join-analyze",
                "correlated-analyze",
                "lateral-analyze",
                "select-list-analyze",
                "derived-select-list-analyze",
                "order-by-subquery-analyze",
                "aggregated-subquery-analyze",
                "subquery-once-analyze",
                "not-in-analyze",
                "cte-twice-analyze",
                "recursive-analyze",
                "weedout-analyze"
            })
    void theOwnTimesAddUpToTheWhole(String name) {
        PlanNode root = root(read(name));

        assertThat(rounded(steps(root)
                        .mapToDouble(step -> Objects.requireNonNull(step.ownTimeMs()))
                        .sum()))
                .isEqualTo(rounded(root.timeMs()));
    }

    /** A text of the user's may look like a condition or a subquery, and may be long. */
    @ParameterizedTest
    @ValueSource(strings = {"a", "=", " = ", "(", "'", "`", "a.", "/* select#2 */ ", "(select #2)", " and "})
    void aLongTextInAConditionIsReadAtOnce(String part) {
        String text = part.repeat(500_000 / part.length());
        String join = joinOf(filtered("a", "(a.note = '" + text + "')"), filtered("b", "(b.note = '" + text + "')"));
        String plan = "{\"query\": \"/* select#1 */ select '" + text + "'\", \"query_plan\": " + join + "}";

        assertThat(assertTimeoutPreemptively(
                                Duration.ofSeconds(5), () -> root(MySqlPlanReader.read(plan, "select 1", true)))
                        .children())
                .hasSize(2);
    }

    /** A table scan is all the plan has to say about a table without statistics of its own. */
    @Test
    void aSystemTableIsNoFullScan() {
        PlanNode scan = root(read("performance-schema-analyze"));

        assertThat(scan.fullScan()).isNull();
        assertThat(scan.traits()).isEqualTo(Set.of(PlanTrait.ESTIMATE_IS_A_GUESS));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "-> Table scan on big",
                "{\"query_plan\": {\"operation\": \"Table",
                "[]",
                "{}",
                "{\"query_plan\": 1}"
            })
    void aPlanThatCannotBeReadIsShownAsText(String raw) {
        assertThat(MySqlPlanReader.read(raw, "select 1", false))
                .isEqualTo(new StatementPlan(null, raw, List.of(), false));
    }

    private static String joinOf(String left, String right) {
        return """
                {"operation": "Inner hash join (no condition)", "access_type": "join", "join_algorithm": "hash",
                 "join_type": "inner join", "hash_condition": [], "actual_rows": 9, "actual_loops": 1,
                 "inputs": [%s, %s]}""".formatted(left, right);
    }

    private static String filtered(String alias, String condition) {
        return """
                {"operation": "Filter: %2$s", "condition": "%2$s", "access_type": "filter",
                 "actual_rows": 3, "actual_loops": 1, "inputs": [
                   {"operation": "Table scan on %1$s", "alias": "%1$s", "table_name": "t", "schema_name": "s",
                    "access_type": "table", "actual_rows": 3, "actual_loops": 1}]}""".formatted(alias, condition);
    }

    /** Of the last temporary table, as a subquery comes after the select it is in. */
    private static Bounds collectedRowsIn(StatementPlan plan) {
        return steps(root(plan))
                .map(PlanNode::collectedRows)
                .filter(Objects::nonNull)
                .reduce((_, last) -> last)
                .orElseThrow();
    }

    private static StatementPlan read(String name) {
        String raw = recorded(name);
        // MySQL's own text has the selects the statement had, unless it ran some while it planned
        String sql = Objects.requireNonNull(PlanJson.text(PlanJson.parse(raw), "query"));
        return MySqlPlanReader.read(raw, sql, name.endsWith("analyze"));
    }

    private static double rounded(@Nullable Double value) {
        return Math.rint(Objects.requireNonNull(value) * 10_000) / 10_000;
    }

    /** From MySQL 9.7 where the name does not say otherwise. */
    private static String recorded(String name) {
        return RecordedPlans.recorded(name.startsWith("mysql") ? name : "mysql97-" + name);
    }
}
