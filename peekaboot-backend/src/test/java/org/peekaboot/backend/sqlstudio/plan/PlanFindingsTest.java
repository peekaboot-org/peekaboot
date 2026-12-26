package org.peekaboot.backend.sqlstudio.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class PlanFindingsTest {

    private int nextId;

    @ParameterizedTest
    @CsvSource({
        "10000, 1000, DISCARDING_SCAN",
        "10000, 1010, LARGE_SCAN",
        "10000, 0, DISCARDING_SCAN",
        "10000, 10000, LARGE_SCAN",
        "10000, , LARGE_SCAN",
        "9999, 0, ",
        "9999, 9999, ",
        ", 1, "
    })
    void aFullScanOfManyRowsIsFoundOnce(@Nullable Double read, @Nullable Double kept, @Nullable FindingType expected) {
        List<Finding> findings = PlanFindings.of(scan(read, kept, null));

        assertThat(findings).extracting(Finding::type).isEqualTo(expected == null ? List.of() : List.of(expected));
    }

    /** The table is small, the work is not. */
    @ParameterizedTest
    @CsvSource({"500, DISCARDING_SCAN", "499, "})
    void rowsDiscardedInEveryPassAddUp(double passes, @Nullable FindingType expected) {
        assertThat(PlanFindings.of(scan(20.0, 1.0, passes)))
                .extracting(Finding::type)
                .isEqualTo(expected == null ? List.of() : List.of(expected));
    }

    @ParameterizedTest
    @CsvSource({
        "100, 1000, REPEATED_SCAN",
        "100, 999, ",
        "100, , ",
        "99, 1000, ",
        "3, 7000, ",
        "3, 40000, REPEATED_SCAN",
        ", 1000, REPEATED_SCAN"
    })
    void aScanRepeatedByANestedLoopIsFoundWhereItAddsUp(
            @Nullable Double rows, @Nullable Double passes, @Nullable FindingType expected) {
        assertThat(PlanFindings.of(scan(rows, rows, passes)))
                .extracting(Finding::type)
                .isEqualTo(expected == null ? List.of() : List.of(expected));
    }

    @ParameterizedTest
    @CsvSource({
        "100, 1100, true",
        "111, 1110, false",
        "112, 1112, false",
        "1112, 112, false",
        "1000, 0, true",
        "999, 0, false",
        "2000, 200, true",
        "1999, 200, false",
        ", 5000, false",
        "5000, , false"
    })
    void anEstimateIsOffByTenTimesAndAThousandRows(@Nullable Double estimated, @Nullable Double actual, boolean found) {
        assertThat(PlanFindings.of(measured(estimated, actual, 1.0)).isEmpty()).isEqualTo(!found);
    }

    /** An index lookup that is expected to find one row and finds none is no reason to worry. */
    @ParameterizedTest
    @CsvSource({
        "100000, 0, 1000, true",
        "99000, 0, 1000, false",
        "1000, 0, 10, true",
        "900, 0, 9, false",
        "1000, 0, 0, false"
    })
    void anEstimateIsComparedLoopByLoop(double estimated, double actual, double loops, boolean found) {
        assertThat(PlanFindings.of(measured(estimated, actual, loops)).isEmpty())
                .isEqualTo(!found);
    }

    @ParameterizedTest
    @CsvSource({"5000, 10, false", "10, 5000, true"})
    void aStepThatStoppedEarlyMayReturnFewerRowsThanEstimated(double estimated, double actual, boolean found) {
        PlanNode node = node(estimated, actual, 1.0, null, null, Set.of(PlanTrait.MAY_STOP_EARLY));

        assertThat(PlanFindings.of(node).isEmpty()).isEqualTo(!found);
    }

    @ParameterizedTest
    @CsvSource({"JOIN_WITHOUT_CONDITION, UNCONDITIONED_JOIN", "SPILLED_TO_DISK, SPILL"})
    void whatTheReaderSawIsAWarning(PlanTrait trait, FindingType expected) {
        PlanNode node = node(null, null, null, null, null, Set.of(trait));

        assertThat(PlanFindings.of(node)).singleElement().satisfies(finding -> {
            assertThat(finding.type()).isEqualTo(expected);
            assertThat(finding.severity()).isEqualTo(Severity.WARNING);
        });
    }

    /** Grouping a few rows in one costs nothing. Silent where it can't be more, a warning where it can't be less. */
    @ParameterizedTest
    @CsvSource({
        "999, 999, ",
        "1000, 1000, NOTE",
        "9999, 9999, NOTE",
        "10000, 10000, WARNING",
        "0, 999, ",
        "0, 1000, NOTE",
        "9999, 1000000, NOTE",
        "10000, 1000000, WARNING",
        "0, , NOTE",
        "10000, , WARNING"
    })
    void aTemporaryTableIsJudgedByTheRowsItCollects(
            double atLeast, @Nullable Double atMost, @Nullable Severity expected) {
        assertThat(PlanFindings.of(temporaryTable(null, new Bounds(atLeast, atMost))))
                .extracting(Finding::type, Finding::severity)
                .isEqualTo(expected == null ? List.of() : List.of(tuple(FindingType.TEMPORARY_TABLE, expected)));
    }

    @Test
    void aTemporaryTableSaysHowManyRowsItCollectedOrIsExpectedToWhereThatIsKnown() {
        String advice = " in a temporary table. An index that delivers them already grouped or sorted usually helps"
                + " where one table has all the columns they are grouped by.";

        assertThat(PlanFindings.of(temporaryTable(1.0, Bounds.exactly(5_000))))
                .extracting(Finding::text)
                .containsExactly("Collected 5,000 rows" + advice);
        assertThat(PlanFindings.of(temporaryTable(null, Bounds.exactly(5_000))))
                .extracting(Finding::text)
                .containsExactly("Expected to collect 5,000 rows" + advice);
        assertThat(PlanFindings.of(temporaryTable(null, new Bounds(5_000, 50_000.0))))
                .extracting(Finding::text)
                .containsExactly("Collects its rows" + advice);
    }

    @Test
    void aSmallTemporaryTableComesAfterTheWarnings() {
        PlanNode discarding = scan(20_000.0, 1.0, null);
        PlanNode root = temporaryTable(1.0, Bounds.exactly(1_000), discarding);

        assertThat(PlanFindings.of(root))
                .extracting(Finding::type)
                .containsExactly(FindingType.DISCARDING_SCAN, FindingType.TEMPORARY_TABLE);
    }

    @Test
    void theSlowestStepIsTheOneWithTheMostTimeOfItsOwn() {
        PlanNode sort = timed(60.0, Set.of(), timed(30.0, Set.of()));
        PlanNode root = timed(10.0, Set.of(), sort);

        assertThat(PlanFindings.of(root))
                .containsExactly(new Finding(
                        FindingType.SLOWEST_STEP,
                        Severity.NOTE,
                        sort.id(),
                        "Took 60.00 ms of its own, the most of all steps."
                                + " Making this step cheaper usually helps the most."));
    }

    @ParameterizedTest
    @CsvSource({"9.99, false", "10, true"})
    void aQuickStepIsNotCalledTheSlowest(double ownTimeMs, boolean found) {
        assertThat(PlanFindings.of(timed(ownTimeMs, Set.of())).isEmpty()).isEqualTo(!found);
    }

    /** What it waited for is not to be seen in the plan, and the next slowest is not the slowest. */
    @Test
    void waitingIsNotTheSlowestStep() {
        PlanNode scan = timed(30.0, Set.of());

        assertThat(PlanFindings.of(timed(60.0, Set.of(PlanTrait.WAITS_FOR_PROCESSES), scan)))
                .isEmpty();
        assertThat(PlanFindings.of(timed(20.0, Set.of(PlanTrait.WAITS_FOR_PROCESSES), timed(30.0, Set.of()))))
                .hasSize(1);
    }

    @Test
    void onlyTheLowestWrongEstimateIsReported() {
        PlanNode leaf = measured(5.0, 5_000.0, 1.0);
        PlanNode join = node(5.0, 5_000.0, 1.0, null, null, Set.of(), leaf, measured(10.0, 10.0, 1.0));

        assertThat(PlanFindings.of(node(5.0, 5_000.0, 1.0, null, null, Set.of(), join)))
                .singleElement()
                .extracting(Finding::nodeId)
                .isEqualTo(leaf.id());
    }

    @Test
    void anEstimateTooSmallToReportDoesNotExplainALargerOneAboveIt() {
        PlanNode root = node(5.0, 5_000.0, 1.0, null, null, Set.of(), measured(5.0, 500.0, 1.0));

        assertThat(PlanFindings.of(root))
                .extracting(Finding::type, Finding::nodeId)
                .containsExactly(tuple(FindingType.ESTIMATE_OFF, root.id()));
    }

    /** Statistics help neither the guess nor what is reckoned from it, even where it happens to be right. */
    @Test
    void aGuessSilencesTheStepsAboveIt() {
        PlanNode guess = node(1_000.0, 1_000.0, 1.0, null, null, Set.of(PlanTrait.ESTIMATE_IS_A_GUESS));
        PlanNode wrongGuess = node(1_000.0, 5.0, 1.0, null, null, Set.of(PlanTrait.ESTIMATE_IS_A_GUESS));

        assertThat(PlanFindings.of(node(5.0, 5_000.0, 1.0, null, null, Set.of(), guess)))
                .isEmpty();
        assertThat(PlanFindings.of(wrongGuess)).isEmpty();
    }

    @Test
    void rowsCountedAgainDoNotMakeAnEstimateWrong() {
        PlanNode rewound = node(5.0, 5_000.0, 1.0, null, null, Set.of(PlanTrait.COUNTS_ROWS_AGAIN));

        assertThat(PlanFindings.of(rewound)).isEmpty();
        assertThat(PlanFindings.of(node(5.0, 5_000.0, 1.0, null, null, Set.of(), rewound)))
                .hasSize(1);
    }

    @Test
    void aPlanWithoutValuesHasNoFindings() {
        PlanNode child = node(null, null, null, null, new FullScan(null, null, null, null), Set.of());

        assertThat(PlanFindings.of(node(null, null, null, null, null, Set.of(), child)))
                .isEmpty();
    }

    @Test
    void warningsComeBeforeNotes() {
        PlanNode discarding = scan(20_000.0, 1.0, null);
        PlanNode root = node(null, null, null, null, new FullScan(20_000.0, null, null, null), Set.of(), discarding);

        assertThat(PlanFindings.of(root))
                .extracting(Finding::type)
                .containsExactly(FindingType.DISCARDING_SCAN, FindingType.LARGE_SCAN);
    }

    @Test
    void aFindingSaysWhatWasExpectedOrWhatHappened() {
        FullScan fullScan = new FullScan(200_000.0, null, 200.0, null);

        assertThat(PlanFindings.of(node(null, null, null, null, fullScan, Set.of())))
                .extracting(Finding::text)
                .containsExactly("Expected to read 200,000 rows of public.big and keep 200."
                        + " An index usually helps where the condition compares a column itself with a value.");
        assertThat(PlanFindings.of(node(null, null, 1.0, null, fullScan, Set.of())))
                .extracting(Finding::text)
                .containsExactly("Read 200,000 rows of public.big and kept 200."
                        + " An index usually helps where the condition compares a column itself with a value.");
    }

    /** Nobody knows how much of the table a scan reads that may stop early. */
    @ParameterizedTest
    @CsvSource({"3, 2000, ", "99, 1000, ", "100, 1000, REPEATED_SCAN", "1000000, 1, "})
    void theSizeOfTheTableOnlyBoundsARepeatedScan(double size, double passes, @Nullable FindingType expected) {
        FullScan scan = new FullScan(null, size, 1.0, passes);

        assertThat(PlanFindings.of(node(null, null, null, null, scan, Set.of())))
                .extracting(Finding::type)
                .isEqualTo(expected == null ? List.of() : List.of(expected));
    }

    @Test
    void aRepeatedScanSaysHowOftenItRuns() {
        FullScan repeated = new FullScan(100.0, null, 100.0, 1_500.0);
        String advice = " times, once for each row of another step."
                + " An index usually helps where a pass compares a column itself with a value of that row.";

        assertThat(PlanFindings.of(node(null, null, null, null, repeated, Set.of())))
                .extracting(Finding::text)
                .containsExactly("Expected to scan public.big 1,500" + advice);
        assertThat(PlanFindings.of(node(null, null, 1_500.0, null, repeated, Set.of())))
                .extracting(Finding::text)
                .containsExactly("Scanned public.big 1,500" + advice);
    }

    @Test
    void rowsReadInSeveralPassesAreNamedAsSuch() {
        assertThat(PlanFindings.of(scan(100.0, 1.0, 500.0)))
                .extracting(Finding::text)
                .singleElement()
                .asString()
                .startsWith("Expected to read 50,000 rows of public.big in 500 passes and keep 500.");
    }

    @ParameterizedTest
    @EnumSource
    void onlyALargeScanAndTheSlowestStepAreUsuallyNotes(FindingType type) {
        assertThat(type.severity())
                .isEqualTo(
                        type == FindingType.LARGE_SCAN || type == FindingType.SLOWEST_STEP
                                ? Severity.NOTE
                                : Severity.WARNING);
    }

    private PlanNode scan(@Nullable Double read, @Nullable Double kept, @Nullable Double passes) {
        return node(null, null, null, null, new FullScan(read, null, kept, passes), Set.of());
    }

    private PlanNode measured(@Nullable Double estimated, @Nullable Double actual, double loops) {
        return node(estimated, actual, loops, null, null, Set.of());
    }

    private PlanNode timed(double ownTimeMs, Set<PlanTrait> traits, PlanNode... children) {
        return node(null, null, 1.0, ownTimeMs, null, traits, children);
    }

    private PlanNode temporaryTable(@Nullable Double loops, Bounds collectedRows, PlanNode... children) {
        return node(null, null, loops, null, null, collectedRows, Set.of(PlanTrait.TEMPORARY_TABLE), children);
    }

    private PlanNode node(
            @Nullable Double estimatedRows,
            @Nullable Double actualRows,
            @Nullable Double loops,
            @Nullable Double ownTimeMs,
            @Nullable FullScan fullScan,
            Set<PlanTrait> traits,
            PlanNode... children) {
        return node(estimatedRows, actualRows, loops, ownTimeMs, fullScan, null, traits, children);
    }

    private PlanNode node(
            @Nullable Double estimatedRows,
            @Nullable Double actualRows,
            @Nullable Double loops,
            @Nullable Double ownTimeMs,
            @Nullable FullScan fullScan,
            @Nullable Bounds collectedRows,
            Set<PlanTrait> traits,
            PlanNode[] children) {
        int id = nextId;
        nextId++;
        return new PlanNode(
                id,
                "Step",
                "public.big",
                null,
                estimatedRows,
                actualRows,
                loops,
                null,
                null,
                ownTimeMs,
                fullScan,
                collectedRows,
                traits,
                List.of(children));
    }
}
