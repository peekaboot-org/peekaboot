package org.peekaboot.backend.sqlstudio.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.peekaboot.backend.sqlstudio.plan.RecordedPlans.root;
import static org.peekaboot.backend.sqlstudio.plan.RecordedPlans.stepOf;
import static org.peekaboot.backend.sqlstudio.plan.RecordedPlans.steps;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.sqlstudio.plan.PostgresPlanReader.Table;

/** The plans were recorded on PostgreSQL 19. The ones that ran the statement are named analyze. */
class PostgresPlanReaderTest {

    private static final Table BIG = new Table("public", "big");

    private static final Map<Table, Double> SIZES = Map.of(
            BIG,
            200_000.0,
            new Table("public", "bills"),
            30_000.0,
            new Table("public", "brackets"),
            3.0,
            new Table("public", "one_row"),
            1.0);

    @Test
    void aFullScanThatDiscardsMostRowsIsFound() {
        StatementPlan plan = read("fullscan-analyze");

        PlanNode scan = root(plan);
        assertThat(scan)
                .isEqualTo(new PlanNode(
                        0,
                        "Seq Scan",
                        "big",
                        "(amount = 5)",
                        199.0,
                        200.0,
                        1.0,
                        3774.0,
                        7.441,
                        7.441,
                        new FullScan(200_000.0, null, 200.0, null),
                        null,
                        Set.of(),
                        List.of()));
        assertThat(plan.timings()).isTrue();
        assertThat(plan.raw()).isEqualTo(recorded("fullscan-analyze"));
        assertThat(plan.findings()).extracting(Finding::type).containsExactly(FindingType.DISCARDING_SCAN);
    }

    @Test
    void anEstimateTakesTheTablesSizeFromTheDatabase() {
        Set<Table> asked = new HashSet<>();

        StatementPlan plan = PostgresPlanReader.read(recorded("filter-estimate"), false, tables -> {
            asked.addAll(tables);
            return Map.of(BIG, 200_000.0);
        });

        assertThat(asked).containsExactly(BIG);
        assertThat(root(plan).target()).isEqualTo("public.big");
        assertThat(root(plan).fullScan()).isEqualTo(new FullScan(200_000.0, 200_000.0, 199.0, null));
        assertThat(plan.findings()).extracting(Finding::type).containsExactly(FindingType.DISCARDING_SCAN);
    }

    @Test
    void aTableOfUnknownSizeGivesNoFinding() {
        StatementPlan plan = PostgresPlanReader.read(recorded("filter-estimate"), false, _ -> Map.of());

        assertThat(root(plan).fullScan()).isEqualTo(new FullScan(null, null, 199.0, null));
        assertThat(plan.findings()).isEmpty();
    }

    @Test
    void aTableWithoutASchemaHasNoKnownSize() {
        String plan = "[{\"Plan\": {\"Node Type\": \"Seq Scan\", \"Plan Rows\": 5, \"Filter\": \"(a = 1)\"}}]";

        assertThat(root(PostgresPlanReader.read(plan, false, _ -> Map.of())).fullScan())
                .isEqualTo(new FullScan(null, null, 5.0, null));
    }

    /** Nobody knows how far the scan gets before it has found the rows. */
    @Test
    void aScanUnderALimitIsNotExpectedToReadTheWholeTable() {
        StatementPlan plan = read("limit-estimate");

        PlanNode scan = root(plan).children().getFirst();
        assertThat(scan.fullScan()).isEqualTo(new FullScan(null, 200_000.0, 199.0, null));
        assertThat(scan.traits()).containsExactly(PlanTrait.MAY_STOP_EARLY);
        assertThat(plan.findings()).isEmpty();
    }

    /** The sort has to see every row first. */
    @Test
    void aSortedScanUnderALimitReadsTheWholeTable() {
        assertThat(read("sort-limit-estimate").findings())
                .extracting(Finding::type)
                .containsExactly(FindingType.DISCARDING_SCAN);
    }

    @ParameterizedTest
    @CsvSource({"198, , ", "199, , 199", "200, 200, 200"})
    void aTableNoLargerThanWhatIsKeptOfItHasNoKnownSize(double size, @Nullable Double read, @Nullable Double atMost) {
        StatementPlan plan = PostgresPlanReader.read(recorded("filter-estimate"), false, _ -> Map.of(BIG, size));

        assertThat(root(plan).fullScan()).isEqualTo(new FullScan(read, atMost, 199.0, null));
    }

    /** A merge join is done when one of its sides is, and a limit reaches through a CTE and a sorted aggregate. */
    @ParameterizedTest
    @ValueSource(strings = {"limit-analyze", "cte-limit-analyze", "group-limit-analyze", "merge-join-analyze"})
    void aStepStoppedEarlyWasNotEstimatedWrongly(String name) {
        assertThat(read(name).findings()).isEmpty();
    }

    @Test
    void aSemiJoinStopsItsInnerSideEarly() {
        PlanNode join = root(read("semi-analyze"));

        assertThat(join.children())
                .extracting(PlanNode::target, PlanNode::traits)
                .containsExactly(
                        tuple("public.item i", Set.of()),
                        tuple("public.big b using fk_small", Set.of(PlanTrait.MAY_STOP_EARLY)));
    }

    @Test
    void aSortOnDiskIsFound() {
        StatementPlan plan = read("sort-spill-analyze");

        assertThat(root(plan).operation()).isEqualTo("Sort");
        assertThat(plan.findings())
                .extracting(Finding::type, Finding::nodeId)
                .containsExactly(
                        tuple(FindingType.SPILL, 0),
                        tuple(FindingType.LARGE_SCAN, 1),
                        tuple(FindingType.SLOWEST_STEP, 0));
    }

    @Test
    void aHashInSeveralBatchesIsFound() {
        StatementPlan plan = read("hash-batches-analyze");

        PlanNode join = root(plan).children().getFirst();
        PlanNode hash = join.children().getLast();
        assertThat(hash.operation()).isEqualTo("Hash");
        assertThat(join.condition()).isEqualTo("((x.name)::text = (y.name)::text)");
        assertThat(plan.findings())
                .extracting(Finding::type, Finding::nodeId)
                .contains(tuple(FindingType.SPILL, hash.id()), tuple(FindingType.SLOWEST_STEP, join.id()));
    }

    /** A sort or a hash of a parallel plan reports from each process. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "\"Sort Space Type\": \"Disk\" | true",
                "\"Sort Space Type\": \"Memory\" | false",
                "\"Hash Batches\": 2 | true",
                "\"Hash Batches\": 1 | false",
                "\"HashAgg Batches\": 5 | true",
                "\"HashAgg Batches\": 0 | false",
                "\"Workers\": [{\"Sort Space Type\": \"Memory\"}, {\"Sort Space Type\": \"Disk\"}] | true"
            })
    void aSpillIsReportedInSeveralWays(String property, boolean spilled) {
        StatementPlan plan = PostgresPlanReader.read(
                "[{\"Plan\": {\"Node Type\": \"Step\", " + property + "}}]", true, _ -> Map.of());

        assertThat(root(plan).traits().contains(PlanTrait.SPILLED_TO_DISK)).isEqualTo(spilled);
    }

    @Test
    void rowsOfParallelProcessesAddUpAndTheirTimeDoesNot() {
        StatementPlan plan = read("parallel-gather-analyze");

        PlanNode scan = root(plan)
                .children()
                .getFirst()
                .children()
                .getFirst()
                .children()
                .getFirst();
        assertThat(scan.operation()).isEqualTo("Parallel Seq Scan");
        assertThat(scan.loops()).isEqualTo(3);
        assertThat(scan.actualRows()).isEqualTo(2_000);
        assertThat(scan.estimatedRows()).isEqualTo(742 * 3);
        assertThat(scan.timeMs()).isEqualTo(2.617);
        FullScan fullScan = Objects.requireNonNull(scan.fullScan());
        assertThat(Objects.requireNonNull(fullScan.rowsRead())).isBetween(199_999.0, 200_001.0);
        assertThat(fullScan.passes()).isNull();
        assertThat(plan.findings())
                .extracting(Finding::type, Finding::nodeId)
                .containsExactly(tuple(FindingType.DISCARDING_SCAN, 3));
    }

    /** Three processes did 1,000 loops each, and one of them alone the last step. */
    @Test
    void loopsWithinAParallelProcessAddUp() {
        PlanNode gather = readRoot("""
                {"Node Type": "Gather", "Actual Loops": 1, "Actual Total Time": 100, "Plans": [
                  {"Node Type": "Nested Loop", "Parent Relationship": "Outer", "Actual Loops": 3,
                   "Actual Total Time": 90, "Plans": [
                    {"Node Type": "Index Scan", "Parent Relationship": "Inner", "Actual Loops": 3000,
                     "Actual Total Time": 0.05},
                    {"Node Type": "Result", "Parent Relationship": "Member", "Actual Loops": 1,
                     "Actual Total Time": 7}]}]}
                """);

        assertThat(steps(gather)).extracting(PlanNode::timeMs).containsExactly(100.0, 90.0, 50.0, 7.0);
    }

    /** Each subquery hangs below the sort, and only the scan that reads it waits for it. */
    @Test
    void aSubquerysTimeCountsOnlyInTheStepThatReadsIt() {
        PlanNode sort = readRoot("""
                {"Node Type": "Sort", "Actual Loops": 1, "Actual Total Time": 100, "Plans": [
                  {"Node Type": "Result", "Parent Relationship": "InitPlan", "Subplan Name": "InitPlan expr_1",
                   "Actual Loops": 1, "Actual Total Time": 40},
                  {"Node Type": "Result", "Parent Relationship": "InitPlan", "Subplan Name": "InitPlan expr_2",
                   "Actual Loops": 0, "Actual Total Time": 0},
                  {"Node Type": "Seq Scan", "Parent Relationship": "Outer", "Actual Loops": 1,
                   "Actual Total Time": 39.9, "Filter": "(a < (InitPlan expr_1).col1)"}]}
                """);

        assertThat(steps(sort)).extracting(PlanNode::ownTimeMs).containsExactly(60.1, 40.0, 0.0, 0.0);
    }

    /** The second scan of the common table expression never ran. */
    @Test
    void aCommonTableExpressionIsReadByTheScanThatRan() {
        PlanNode append = readRoot("""
                {"Node Type": "Append", "Actual Loops": 1, "Actual Total Time": 50, "Plans": [
                  {"Node Type": "Result", "Parent Relationship": "InitPlan", "Subplan Name": "CTE x",
                   "Actual Loops": 1, "Actual Total Time": 30},
                  {"Node Type": "CTE Scan", "Parent Relationship": "Member", "CTE Name": "x",
                   "Actual Loops": 1, "Actual Total Time": 45},
                  {"Node Type": "CTE Scan", "Parent Relationship": "Member", "CTE Name": "x",
                   "Actual Loops": 0, "Actual Total Time": 0}]}
                """);

        assertThat(steps(append)).extracting(PlanNode::ownTimeMs).containsExactly(5.0, 30.0, 15.0, 0.0);
    }

    /** Up to version 16 a result is a number, which a text, a name or a longer number may hold as well. */
    @Test
    void aNumberedResultIsReadWhereItStandsAlone() {
        PlanNode sort = readRoot("""
                {"Node Type": "Sort", "Actual Loops": 1, "Actual Total Time": 100, "Plans": [
                  {"Node Type": "Result", "Parent Relationship": "InitPlan",
                   "Subplan Name": "InitPlan 2 (returns $1,$2)", "Actual Loops": 1, "Actual Total Time": 30},
                  {"Node Type": "Nested Loop", "Parent Relationship": "Outer", "Actual Loops": 1,
                   "Actual Total Time": 90, "Join Filter": "(a.x < $2)", "Plans": [
                    {"Node Type": "Seq Scan", "Parent Relationship": "Outer", "Actual Loops": 1,
                     "Actual Total Time": 20, "Filter": "((a.price = '$2') AND (a.us$2 > $20))"},
                    {"Node Type": "Seq Scan", "Parent Relationship": "Inner", "Actual Loops": 1,
                     "Actual Total Time": 10}]}]}
                """);

        assertThat(steps(sort)).extracting(PlanNode::ownTimeMs).containsExactly(10.0, 30.0, 30.0, 20.0, 10.0);
    }

    /** Neither the statement's timeout nor a cancel reaches the reader. */
    @Test
    void aLongTextInAConditionIsReadAtOnce() {
        String join = """
                {"Node Type": "Nested Loop", "Join Type": "Inner", "Plans": [
                  {"Node Type": "Seq Scan", "Parent Relationship": "Outer", "Alias": "a", "Plan Rows": 100,
                   "Output": ["a.id", "'%1$s'::text"], "Filter": "(a.note = '%1$s'::text)"},
                  {"Node Type": "Seq Scan", "Parent Relationship": "Inner", "Alias": "b", "Plan Rows": 100,
                   "Output": ["b.id", "'%1$s'::text"], "Filter": "(b.note <> '%1$s'::text)"}]}
                """.formatted("a".repeat(500_000));

        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> readRoot(join))
                        .traits())
                .containsExactly(PlanTrait.JOIN_WITHOUT_CONDITION);
    }

    /** Two subqueries may each have their own {@code x}, and the plan does not say which one a scan reads. */
    @Test
    void namesakesLeaveEveryOwnTimeOpen() {
        PlanNode append = readRoot("""
                {"Node Type": "Append", "Actual Loops": 1, "Actual Total Time": 50, "Plans": [
                  {"Node Type": "Result", "Parent Relationship": "InitPlan", "Subplan Name": "CTE x",
                   "Actual Loops": 1, "Actual Total Time": 30},
                  {"Node Type": "Result", "Parent Relationship": "InitPlan", "Subplan Name": "CTE x",
                   "Actual Loops": 0, "Actual Total Time": 0},
                  {"Node Type": "CTE Scan", "Parent Relationship": "Member", "CTE Name": "x",
                   "Actual Loops": 1, "Actual Total Time": 45}]}
                """);

        assertThat(steps(append)).extracting(PlanNode::ownTimeMs).containsOnlyNulls();
    }

    /** PostgreSQL estimates the rows of one process, and the leader does part of a worker's share. */
    @Test
    void theEstimateOfAParallelScanCoversAllProcesses() {
        StatementPlan plan = read("parallel-estimate");

        FullScan fullScan =
                Objects.requireNonNull(root(plan).children().getFirst().fullScan());
        assertThat(Objects.requireNonNull(fullScan.rowsKept())).isBetween(18_016.0, 18_018.0);
        assertThat(plan.findings()).extracting(Finding::type).containsExactly(FindingType.DISCARDING_SCAN);
    }

    @ParameterizedTest
    @CsvSource({"repeated-scan-estimate, 500", "repeated-scan-analyze, "})
    void aScanRepeatedByANestedLoopIsFound(String name, @Nullable Double atMost) {
        StatementPlan plan = read(name);

        PlanNode inner = root(plan).children().getLast();
        assertThat(inner.fullScan()).isEqualTo(new FullScan(500.0, atMost, 500.0, 2_000.0));
        assertThat(plan.findings())
                .filteredOn(finding -> finding.severity() == Severity.WARNING)
                .extracting(Finding::type, Finding::nodeId)
                .containsExactly(tuple(FindingType.REPEATED_SCAN, inner.id()));
    }

    /** The plan says what the filter keeps, and not how large the table is. */
    @Test
    void aRepeatedScanOfATableOfUnknownSizeIsFound() {
        assertThat(PostgresPlanReader.read(recorded("tiny-table-limit-estimate"), false, _ -> Map.of())
                        .findings())
                .extracting(Finding::type)
                .containsExactly(FindingType.REPEATED_SCAN);
    }

    @Test
    void aLimitMayEndTheLoopBeforeItRepeatsTheScan() {
        assertThat(read("repeated-scan-limit-estimate").findings()).isEmpty();
    }

    @Test
    void theLoopsAroundAScanMultiply() {
        PlanNode innerJoin = root(read("nested-twice-estimate")).children().getLast();

        assertThat(innerJoin.children())
                .extracting(PlanNode::fullScan)
                .containsExactly(new FullScan(null, null, 167.0, 4.0), new FullScan(500.0, 500.0, 500.0, 4.0 * 167));
    }

    /** The second reads its inner side through an index that has nothing to do with the join. */
    @ParameterizedTest
    @ValueSource(strings = {"cross-join-estimate", "cross-join-index-estimate"})
    void aJoinWithoutAConditionIsFound(String name) {
        assertThat(PostgresPlanReader.read(recorded(name), false, _ -> Map.of()).findings())
                .extracting(Finding::type, Finding::nodeId)
                .containsExactly(tuple(FindingType.UNCONDITIONED_JOIN, 0));
    }

    /** The scan below a Materialize runs once, however often the join asks for its rows. */
    @Test
    void aMaterializedScanIsNotRepeated() {
        PlanNode materialize = root(read("cross-join-estimate")).children().getLast();

        assertThat(materialize.children().getFirst().fullScan()).isEqualTo(new FullScan(500.0, 500.0, 500.0, null));
    }

    /**
     * An index condition two steps down, or one that names a count instead of a table, a function called with the other side's column, and a condition that became a
     * constant on both sides, which leaves one row on one of them.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "index-join-estimate",
                "count-join-estimate",
                "function-join-estimate",
                "partitioned-join-estimate",
                "quoted-join-estimate",
                "one-row-join-estimate"
            })
    void aJoinWhoseConditionSitsElsewhereIsNotFound(String name) {
        assertThat(PostgresPlanReader.read(recorded(name), false, _ -> Map.of()).findings())
                .extracting(Finding::type)
                .doesNotContain(FindingType.UNCONDITIONED_JOIN);
    }

    /** PostgreSQL writes a number where it cannot find what a condition refers to. */
    @Test
    void anIndexConditionThatNamesNoTableMayBeTheJoins() {
        PlanNode join = readRoot("""
                {"Node Type": "Nested Loop", "Join Type": "Inner", "Plans": [
                  {"Node Type": "Seq Scan", "Parent Relationship": "Outer", "Alias": "a", "Plan Rows": 100},
                  {"Node Type": "Index Scan", "Parent Relationship": "Inner", "Alias": "b", "Plan Rows": 5,
                   "Index Cond": "(b.a_id = $1)"}]}
                """);

        assertThat(join.traits()).isEmpty();
    }

    /** Written {@code 5 = a.x and a.x = b.x}, and PostgreSQL keeps the order of the first. */
    @Test
    void aSharedValueIsFoundOnEitherSideOfTheSign() {
        PlanNode join = readRoot("""
                {"Node Type": "Nested Loop", "Join Type": "Inner", "Plans": [
                  {"Node Type": "Seq Scan", "Parent Relationship": "Outer", "Alias": "a", "Plan Rows": 100,
                   "Filter": "(5 = a.x)"},
                  {"Node Type": "Seq Scan", "Parent Relationship": "Inner", "Alias": "b", "Plan Rows": 100,
                   "Filter": "(b.x = 5)"}]}
                """);

        assertThat(join.traits()).isEmpty();
    }

    /** PostgreSQL has no plan step that counts as a temporary table. */
    @ParameterizedTest
    @CsvSource({
        "DISCARDING_SCAN, filter-estimate",
        "DISCARDING_SCAN, fullscan-analyze",
        "LARGE_SCAN, sort-spill-analyze",
        "REPEATED_SCAN, repeated-scan-estimate",
        "REPEATED_SCAN, correlated-estimate",
        "REPEATED_SCAN, correlated-analyze",
        "REPEATED_SCAN, large-table-limit-estimate",
        "REPEATED_SCAN, large-table-lookup-estimate",
        "UNCONDITIONED_JOIN, cross-join-estimate",
        "UNCONDITIONED_JOIN, cross-join-index-estimate",
        "UNCONDITIONED_JOIN, cross-join-constants-estimate",
        "SPILL, sort-spill-analyze",
        "SPILL, hash-batches-analyze",
        "ESTIMATE_OFF, wrong-leaf-analyze",
        "SLOWEST_STEP, init-plan-analyze",
        "SLOWEST_STEP, cte-once-analyze"
    })
    void aProblemIsFound(FindingType type, String name) {
        assertThat(read(name).findings()).extracting(Finding::type).contains(type);
    }

    @ParameterizedTest
    @CsvSource({
        "DISCARDING_SCAN, sort-spill-analyze",
        "DISCARDING_SCAN, limit-estimate",
        "DISCARDING_SCAN, large-table-limit-estimate",
        "LARGE_SCAN, limit-estimate",
        "LARGE_SCAN, large-table-limit-estimate",
        "LARGE_SCAN, index-join-estimate",
        "REPEATED_SCAN, cross-join-estimate",
        "REPEATED_SCAN, hashed-subquery-estimate",
        "REPEATED_SCAN, repeated-scan-limit-estimate",
        "REPEATED_SCAN, tiny-table-limit-estimate",
        "REPEATED_SCAN, tiny-table-lookup-estimate",
        "REPEATED_SCAN, tiny-table-lateral-estimate",
        "REPEATED_SCAN, tiny-table-whole-estimate",
        "REPEATED_SCAN, one-row-count-estimate",
        "UNCONDITIONED_JOIN, index-join-estimate",
        "UNCONDITIONED_JOIN, count-join-estimate",
        "UNCONDITIONED_JOIN, function-join-estimate",
        "UNCONDITIONED_JOIN, partitioned-join-estimate",
        "UNCONDITIONED_JOIN, quoted-join-estimate",
        "UNCONDITIONED_JOIN, one-row-join-estimate",
        "UNCONDITIONED_JOIN, same-constant-estimate",
        "UNCONDITIONED_JOIN, same-constant-index-estimate",
        "UNCONDITIONED_JOIN, lateral-values-estimate",
        "UNCONDITIONED_JOIN, lateral-limit-estimate",
        "UNCONDITIONED_JOIN, lateral-count-estimate",
        "UNCONDITIONED_JOIN, joined-by-a-third-table-estimate",
        "UNCONDITIONED_JOIN, union-index-estimate",
        "UNCONDITIONED_JOIN, union-lateral-estimate",
        "SPILL, init-plan-analyze",
        "SPILL, function-analyze",
        "ESTIMATE_OFF, limit-analyze",
        "ESTIMATE_OFF, cte-limit-analyze",
        "ESTIMATE_OFF, cte-nested-limit-analyze",
        "ESTIMATE_OFF, cte-chain-limit-analyze",
        "ESTIMATE_OFF, group-limit-analyze",
        "ESTIMATE_OFF, merge-join-analyze",
        "ESTIMATE_OFF, merge-duplicates-analyze",
        "ESTIMATE_OFF, semi-analyze",
        "ESTIMATE_OFF, bitmap-or-analyze",
        "ESTIMATE_OFF, brin-analyze",
        "ESTIMATE_OFF, empty-hash-analyze",
        "ESTIMATE_OFF, exists-analyze",
        "ESTIMATE_OFF, having-analyze",
        "ESTIMATE_OFF, function-analyze",
        "ESTIMATE_OFF, recursive-analyze",
        "ESTIMATE_OFF, correlated-analyze",
        "ESTIMATE_OFF, window-first-rows-analyze",
        "ESTIMATE_OFF, window-latest-analyze",
        "ESTIMATE_OFF, window-rank-analyze",
        "ESTIMATE_OFF, window-lag-analyze",
        "SLOWEST_STEP, cte-twice-analyze"
    })
    void anEverydayPlanHasNoSuchProblem(FindingType type, String name) {
        assertThat(read(name).findings()).extracting(Finding::type).doesNotContain(type);
    }

    /** The time of a subquery is also inside the step that reads it, and parallel processes share theirs. */
    @ParameterizedTest
    @CsvSource({
        "init-plan-analyze, Seq Scan, public.big",
        "pg16-init-plan-analyze, Seq Scan, public.big",
        "init-plan-output-analyze, Aggregate, ",
        "init-plan-parallel-analyze, Sort, ",
        "cte-once-analyze, Aggregate, ",
        "parallel-sort-analyze, Sort, ",
        "hash-batches-analyze, Hash Join, "
    })
    void theSlowestStepIsBlamed(String name, String operation, @Nullable String target) {
        StatementPlan plan = read(name);

        Finding slowest = plan.findings().getLast();
        assertThat(slowest.type()).isEqualTo(FindingType.SLOWEST_STEP);
        assertThat(stepOf(slowest, plan))
                .extracting(PlanNode::operation, PlanNode::target)
                .containsExactly(operation, target);
    }

    /** The steps above it are as wrong. */
    @ParameterizedTest
    @CsvSource({"wrong-leaf-analyze, public.orders o using orders_pkey", "empty-outer-analyze, public.orders o"})
    void aWrongEstimateIsReportedWhereItStarts(String name, String target) {
        StatementPlan plan = read(name);

        assertThat(plan.findings())
                .filteredOn(finding -> finding.type() == FindingType.ESTIMATE_OFF)
                .extracting(Finding::nodeId)
                .containsExactly(steps(root(plan))
                        .filter(step -> target.equals(step.target()))
                        .findFirst()
                        .orElseThrow()
                        .id());
    }

    @Test
    void aChangeIsNamedByWhatItDoes() {
        PlanNode delete = root(read("delete-estimate"));

        assertThat(delete.operation()).isEqualTo("Delete");
        assertThat(delete.target()).isEqualTo("public.small");
        assertThat(delete.children()).singleElement().extracting(PlanNode::id).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Seq Scan on big", "[{\"Plan\": {\"Node Type\": \"Seq", "[]", "{}", "[{\"Plan\": 1}]"})
    void aPlanThatCannotBeReadIsShownAsText(String raw) {
        StatementPlan plan = PostgresPlanReader.read(raw, false, _ -> Map.of());

        assertThat(plan).isEqualTo(new StatementPlan(null, raw, List.of(), false));
    }

    private static StatementPlan read(String name) {
        return PostgresPlanReader.read(recorded(name), name.endsWith("analyze"), _ -> SIZES);
    }

    private static PlanNode readRoot(String step) {
        return root(PostgresPlanReader.read("[{\"Plan\": " + step + "}]", true, _ -> Map.of()));
    }

    /** From PostgreSQL 19 where the name does not say otherwise. */
    private static String recorded(String name) {
        return RecordedPlans.recorded(name.startsWith("pg") ? name : "pg19-" + name);
    }
}
