package org.peekaboot.backend.sqlstudio.plan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Points out the common problems of a plan. A rule stays silent where the plan leaves out a value it needs. */
final class PlanFindings {

    private static final double MANY_ROWS_READ = 10_000;
    private static final double READ_FOR_EACH_KEPT = 10;
    private static final double MANY_PASSES = 1_000;
    private static final double MANY_ROWS_IN_ALL_PASSES = 100_000;
    private static final double ESTIMATE_OFF_TIMES = 10;
    private static final double ESTIMATE_OFF_ROWS = 100;
    private static final double ESTIMATE_OFF_ROWS_IN_ALL_LOOPS = 1_000;
    private static final double SOME_ROWS_COLLECTED = 1_000;
    private static final double MANY_ROWS_COLLECTED = 10_000;
    private static final double SLOW_STEP_MS = 10;

    private final List<Finding> findings = new ArrayList<>();
    private @Nullable PlanNode slowest;
    private double slowestMs;

    private PlanFindings() {}

    /** Warnings before notes, each in the order of the plan, and the slowest step last. */
    static List<Finding> of(PlanNode root) {
        PlanFindings plan = new PlanFindings();
        plan.examine(root);
        plan.examineEstimates(root);
        plan.findings.sort(Comparator.comparing(Finding::severity).thenComparingInt(Finding::nodeId));
        plan.addSlowestStep();
        return List.copyOf(plan.findings);
    }

    private void examine(PlanNode node) {
        FullScan scan = node.fullScan();
        if (scan != null) {
            examineRowsRead(node, scan);
            examinePasses(node, scan);
        }
        examineTraits(node);
        double ownMs = valueOr(0, node.ownTimeMs());
        if (ownMs > slowestMs) {
            slowest = node;
            slowestMs = ownMs;
        }
        node.children().forEach(this::examine);
    }

    /** Silent where the most time went into waiting, because the plan does not say for which step. */
    private void addSlowestStep() {
        if (slowest != null && slowestMs >= SLOW_STEP_MS && !slowest.traits().contains(PlanTrait.WAITS_FOR_PROCESSES)) {
            add(
                    FindingType.SLOWEST_STEP,
                    slowest,
                    "Took " + String.format(Locale.ROOT, "%,.2f", slowestMs) + " ms of its own, the most of all steps."
                            + " Making this step cheaper usually helps the most.");
        }
    }

    private void examineRowsRead(PlanNode node, FullScan scan) {
        Double readInAPass = scan.rowsRead();
        if (readInAPass == null) {
            return;
        }
        double passes = valueOr(1, scan.passes());
        double read = readInAPass * passes;
        double kept = valueOr(readInAPass, scan.rowsKept()) * passes;
        if (read >= MANY_ROWS_READ && kept * READ_FOR_EACH_KEPT <= read) {
            String seen =
                    ran(node) ? "Read %s rows of %s%s and kept %s." : "Expected to read %s rows of %s%s and keep %s.";
            String inPasses = passes > 1 ? " in " + rows(passes) + " passes" : "";
            add(
                    FindingType.DISCARDING_SCAN,
                    node,
                    seen.formatted(rows(read), tableOf(node), inPasses, rows(kept))
                            + " An index usually helps where the condition compares a column itself with a value.");
        } else if (readInAPass >= MANY_ROWS_READ) {
            String seen = ran(node) ? "Read %s rows of %s" : "Expected to read %s rows of %s";
            add(
                    FindingType.LARGE_SCAN,
                    node,
                    seen.formatted(rows(readInAPass), tableOf(node))
                            + " without an index. Where the statement needs only some of them, a narrower condition"
                            + " with an index usually helps.");
        }
    }

    private void examinePasses(PlanNode node, FullScan scan) {
        double passes = valueOr(1, scan.passes());
        double readInAPass = valueOr(valueOr(MANY_ROWS_IN_ALL_PASSES, scan.rowsAtMost()), scan.rowsRead());
        double read = readInAPass * passes;
        if (passes >= MANY_PASSES && read >= MANY_ROWS_IN_ALL_PASSES) {
            String seen = ran(node) ? "Scanned %s %s times" : "Expected to scan %s %s times";
            add(
                    FindingType.REPEATED_SCAN,
                    node,
                    seen.formatted(tableOf(node), rows(passes))
                            + ", once for each row of another step."
                            + " An index usually helps where a pass compares a column itself with a value of that row.");
        }
    }

    private void examineTraits(PlanNode node) {
        if (node.traits().contains(PlanTrait.JOIN_WITHOUT_CONDITION)) {
            add(
                    FindingType.UNCONDITIONED_JOIN,
                    node,
                    "Pairs every row of one side with every row of the other."
                            + " Unless that is intended, adding a join condition usually helps.");
        }
        if (node.traits().contains(PlanTrait.SPILLED_TO_DISK)) {
            add(
                    FindingType.SPILL,
                    node,
                    "Did not fit in the memory it was allowed and used the disk."
                            + " Fewer rows or columns, or a higher memory limit in the database, usually help.");
        }
        if (node.traits().contains(PlanTrait.TEMPORARY_TABLE)) {
            examineTemporaryTable(node);
        }
    }

    /** A note where it may be many rows or few. */
    private void examineTemporaryTable(PlanNode node) {
        Bounds collected = Objects.requireNonNullElse(node.collectedRows(), Bounds.UNKNOWN);
        if (valueOr(SOME_ROWS_COLLECTED, collected.atMost()) >= SOME_ROWS_COLLECTED) {
            String number = ran(node) ? "Collected %s rows" : "Expected to collect %s rows";
            String seen = collected.known() ? number : "Collects its rows";
            add(
                    FindingType.TEMPORARY_TABLE,
                    collected.atLeast() >= MANY_ROWS_COLLECTED ? Severity.WARNING : Severity.NOTE,
                    node,
                    seen.formatted(rows(collected.atLeast()))
                            + " in a temporary table."
                            + " An index that delivers them already grouped or sorted usually helps where one table"
                            + " has all the columns they are grouped by.");
        }
    }

    /** Reports the lowest wrong estimates, and says whether they explain the ones above {@code node}. */
    private boolean examineEstimates(PlanNode node) {
        boolean explained = node.traits().contains(PlanTrait.ESTIMATE_IS_A_GUESS);
        for (PlanNode child : node.children()) {
            explained |= examineEstimates(child);
        }
        if (explained || !isEstimateOff(node)) {
            return explained;
        }
        add(
                FindingType.ESTIMATE_OFF,
                node,
                "Returned " + rows(valueOr(0, node.actualRows())) + " rows where "
                        + rows(valueOr(0, node.estimatedRows())) + " were expected."
                        + " Newer statistics of the tables usually help, but they say little about a condition that"
                        + " computes on a column or combines several.");
        return true;
    }

    private static boolean isEstimateOff(PlanNode node) {
        Double estimated = node.estimatedRows();
        Double actual = node.actualRows();
        double loops = valueOr(0, node.loops());
        if (estimated == null || actual == null || loops == 0) {
            return false;
        }
        Set<PlanTrait> traits = node.traits();
        if (traits.contains(PlanTrait.COUNTS_ROWS_AGAIN)
                || (actual < estimated && traits.contains(PlanTrait.MAY_STOP_EARLY))) {
            return false;
        }
        // also in one loop, because an estimate is never below one row and many loops that find none would add up
        double apart = Math.abs(estimated - actual);
        return apart / loops >= ESTIMATE_OFF_ROWS
                && apart >= ESTIMATE_OFF_ROWS_IN_ALL_LOOPS
                && Math.max(estimated, actual) >= ESTIMATE_OFF_TIMES * Math.min(estimated, actual);
    }

    private void add(FindingType type, PlanNode node, String text) {
        add(type, type.severity(), node, text);
    }

    private void add(FindingType type, Severity severity, PlanNode node, String text) {
        findings.add(new Finding(type, severity, node.id(), text));
    }

    private static String rows(double rows) {
        return String.format(Locale.ROOT, "%,.0f", rows);
    }

    private static boolean ran(PlanNode node) {
        return node.loops() != null;
    }

    private static String tableOf(PlanNode node) {
        return Objects.requireNonNullElse(node.target(), "the table");
    }

    private static double valueOr(double absent, @Nullable Double value) {
        return value == null ? absent : value;
    }
}
