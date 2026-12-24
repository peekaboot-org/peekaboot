package org.peekaboot.backend.sqlstudio.plan;

import static org.peekaboot.backend.sqlstudio.plan.PlanJson.elements;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.number;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.text;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.times;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.CTE_NAME;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.CTE_SCAN;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.FILTER;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.INIT_PLAN;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.INNER;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.NESTED_LOOP;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.OUTER;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.SUB_PLAN;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.childOf;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.children;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.commonTableOf;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.isGather;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.loopsOf;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.relationshipOf;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.typeOf;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.sqlstudio.plan.PostgresPlanReader.Table;
import tools.jackson.databind.JsonNode;

/** Turns the plan PostgreSQL wrote as JSON into the shared words. */
final class PostgresPlanTree {

    /** They return as many rows as they like: PostgreSQL has no statistics on what a function or a subquery gives. */
    private static final Set<String> GUESSED =
            Set.of("Function Scan", "Table Function Scan", "ProjectSet", CTE_SCAN, "WorkTable Scan", "Recursive Union");

    /** They report no rows, or on a BRIN index ten for each page. */
    private static final Set<String> COUNT_NO_ROWS = Set.of("BitmapAnd", "BitmapOr", "Bitmap Index Scan");

    private static final String RUN_CONDITION = "Run Condition";

    private static final Pattern SUBQUERY = Pattern.compile("\\b(?:InitPlan|SubPlan) |\\$\\d");

    private final boolean timings;
    private final Map<Table, Double> tableSizes;
    private final JsonNode plan;
    private final PostgresTimes times;

    /** Common table expressions that may not be read to their end. */
    private final Set<String> partlyRead = new HashSet<>();

    private int nextId;

    /**
     * What the steps above mean for a step.
     *
     * @param repeated whether a nested loop, or a subquery run for each row, may run it many times
     * @param expectedPasses how often it is expected to run then, null where that is not known
     * @param gathers how often the parallel processes it runs in were started, null outside of a parallel part
     * @param processes the share of the parallel processes in a table, the leader counting for less
     * @param mayStopEarly whether not all its rows may be asked for
     */
    private record Above(
            boolean repeated,
            @Nullable Double expectedPasses,
            @Nullable Double gathers,
            double processes,
            boolean mayStopEarly) {

        private static final Above NOTHING = new Above(false, null, null, 1, false);

        Above mayStopEarly(boolean may) {
            return new Above(repeated, expectedPasses, gathers, processes, may);
        }

        Above repeated(@Nullable Double passes) {
            return new Above(true, passes, gathers, processes, mayStopEarly);
        }

        Above keptOnce() {
            return new Above(repeated, null, gathers, processes, mayStopEarly);
        }

        Above parallel(@Nullable Double times, double shares) {
            return new Above(repeated, expectedPasses, times, shares, mayStopEarly);
        }
    }

    private PostgresPlanTree(JsonNode plan, boolean timings, Map<Table, Double> tableSizes) {
        this.plan = plan;
        this.timings = timings;
        this.tableSizes = tableSizes;
        this.times = new PostgresTimes(plan);
        int known;
        do {
            // one may read another
            known = partlyRead.size();
            findPartlyRead(plan, Above.NOTHING);
        } while (partlyRead.size() > known);
    }

    static PlanNode of(JsonNode plan, boolean timings, Map<Table, Double> tableSizes) {
        return new PostgresPlanTree(plan, timings, tableSizes).node(plan, null, Above.NOTHING);
    }

    private void findPartlyRead(JsonNode step, Above above) {
        String name = text(step, CTE_NAME);
        if (name != null && above.mayStopEarly()) {
            partlyRead.add(name);
        }
        children(step).forEach(child -> findPartlyRead(child, above(step, child, above)));
    }

    /** The tables scanned with a filter, whose size a plan that did not run leaves out. */
    static Set<Table> filteredTables(JsonNode plan) {
        Set<Table> tables = new HashSet<>();
        Table table = tableOf(plan);
        if (isFullScan(plan) && plan.has(FILTER) && table != null) {
            tables.add(table);
        }
        for (JsonNode child : plan.path("Plans")) {
            tables.addAll(filteredTables(child));
        }
        return tables;
    }

    private PlanNode node(JsonNode json, @Nullable JsonNode parent, Above above) {
        int id = nextId;
        nextId++;
        List<PlanNode> children = new ArrayList<>();
        for (JsonNode child : json.path("Plans")) {
            children.add(node(child, json, above(json, child, above)));
        }
        Double loops = number(json, "Actual Loops");
        Double estimated = number(json, "Plan Rows");
        return new PlanNode(
                id,
                operation(json),
                target(json),
                PostgresConditions.conditionOf(json),
                loops == null || loops == 0 ? estimated : times(estimated, loops),
                actualRows(json, loops),
                loops,
                number(json, "Total Cost"),
                times.elapsed(json),
                times.own(json),
                isFullScan(json) ? fullScan(json, above, loops) : null,
                null,
                traits(json, parent, above),
                List.copyOf(children));
    }

    private static @Nullable Double actualRows(JsonNode json, @Nullable Double loops) {
        Double rows = COUNT_NO_ROWS.contains(typeOf(json)) ? null : times(number(json, "Actual Rows"), loops);
        // PostgreSQL gives the average of the loops with two decimals
        return rows == null ? null : Double.valueOf(Math.rint(rows));
    }

    private Above above(JsonNode parent, JsonNode child, Above above) {
        return switch (relationshipOf(child)) {
            case INIT_PLAN -> {
                // runs once, an EXISTS up to its first row and a common table expression as far as it is read
                String commonTable = commonTableOf(child);
                yield Above.NOTHING.mayStopEarly(commonTable == null || partlyRead.contains(commonTable));
            }
            case SUB_PLAN -> subquery(parent, child, above);
            case INNER -> NESTED_LOOP.equals(typeOf(parent)) ? innerSide(parent, above) : aboveInput(parent, above);
            case OUTER -> "Hash Join".equals(typeOf(parent)) ? probingSide(parent, above) : aboveInput(parent, above);
            default -> aboveInput(parent, above);
        };
    }

    private Above aboveInput(JsonNode parent, Above above) {
        return switch (typeOf(parent)) {
            case "Limit", "Merge Join" -> above.mayStopEarly(true);
            case "Gather", "Gather Merge" -> above.parallel(number(parent, "Actual Loops"), processesOf(parent));
            case "WindowAgg" -> above.mayStopEarly(above.mayStopEarly() || parent.has(RUN_CONDITION));
            case "Materialize", "Memoize" -> above.keptOnce();
            case "Sort", "Hash" -> above.keptOnce().mayStopEarly(false);
            case "Aggregate" -> above.mayStopEarly(above.mayStopEarly() && "Sorted".equals(text(parent, "Strategy")));
            default -> above;
        };
    }

    /** Runs at least once for each row its step returns, unless it is hashed. */
    private Above subquery(JsonNode parent, JsonNode child, Above above) {
        String hashed = "hashed " + PostgresJson.subplanNameOf(child);
        Above once = above.mayStopEarly(true);
        return PostgresJson.says(parent, text -> text.contains(hashed))
                ? once.keptOnce()
                : once.repeated(expectedPasses(parent, above));
    }

    private Above innerSide(JsonNode join, Above above) {
        return above.repeated(expectedPasses(childOf(join, OUTER), above))
                .mayStopEarly(above.mayStopEarly() || PostgresConditions.stopsAtTheFirstMatch(join));
    }

    /** One pass for each row of {@code driving}, in every pass of the step itself. */
    private static @Nullable Double expectedPasses(JsonNode driving, Above above) {
        Double rows = above.mayStopEarly() ? null : expectedRows(driving, above);
        Double around = above.expectedPasses();
        return around == null ? rows : times(rows, around);
    }

    /** Asks for one row before it looks into the hash, and for no other when that is empty. */
    private static Above probingSide(JsonNode join, Above above) {
        JsonNode hash = childOf(join, INNER);
        Double hashedRows = number(hash, "Actual Rows");
        boolean empty = hashedRows != null && hashedRows == 0 && loopsOf(hash) > 0;
        return above.mayStopEarly(above.mayStopEarly() || empty);
    }

    private FullScan fullScan(JsonNode json, Above above, @Nullable Double loops) {
        Double rows = number(json, "Actual Rows");
        if (!timings || rows == null || loops == null) {
            return expectedScan(json, above);
        }
        // parallel processes share one pass, and each counts as a loop
        Double passes = isParallel(json) ? above.gathers() : loops;
        if (passes == null || passes == 0) {
            return new FullScan(null, null, null, null);
        }
        Double removed = number(json, "Rows Removed by Filter");
        double kept = rows * loops / passes;
        double read = kept + (removed == null ? 0 : removed) * loops / passes;
        return new FullScan(read, null, kept, above.repeated() ? passes : null);
    }

    private FullScan expectedScan(JsonNode json, Above above) {
        Double kept = expectedRows(json, above);
        Double size = json.has(FILTER) ? sizeOf(json) : kept;
        Double read = kept;
        if (above.mayStopEarly()) {
            read = null;
        } else if (json.has(FILTER)) {
            // a table smaller than what is kept of it has old statistics
            read = size == null || kept == null || size <= kept ? null : size;
        }
        Double atMost = size == null || kept == null || size < kept ? null : size;
        return new FullScan(read, atMost, kept, above.expectedPasses());
    }

    private @Nullable Double sizeOf(JsonNode json) {
        Table table = tableOf(json);
        return table == null ? null : tableSizes.get(table);
    }

    /** PostgreSQL estimates the rows of one process where several share a table. */
    private static @Nullable Double expectedRows(JsonNode json, Above above) {
        return times(number(json, "Plan Rows"), isParallel(json) ? above.processes() : 1.0);
    }

    /** As PostgreSQL's planner counts them: the leader helps with what the workers leave it time for. */
    private static double processesOf(JsonNode gather) {
        Double workers = number(gather, "Workers Planned");
        return workers == null ? 1 : workers + Math.max(0, 1 - 0.3 * workers);
    }

    private Set<PlanTrait> traits(JsonNode json, @Nullable JsonNode parent, Above above) {
        Set<PlanTrait> traits = EnumSet.noneOf(PlanTrait.class);
        addIf(PostgresConditions.pairsEverything(json, plan), PlanTrait.JOIN_WITHOUT_CONDITION, traits);
        addIf(hasSpilled(json), PlanTrait.SPILLED_TO_DISK, traits);
        addIf(above.mayStopEarly(), PlanTrait.MAY_STOP_EARLY, traits);
        addIf(isGuessed(json), PlanTrait.ESTIMATE_IS_A_GUESS, traits);
        addIf(isInnerSideOfAMergeJoin(json, parent), PlanTrait.COUNTS_ROWS_AGAIN, traits);
        addIf(isGather(json), PlanTrait.WAITS_FOR_PROCESSES, traits);
        return Set.copyOf(traits);
    }

    private static void addIf(boolean applies, PlanTrait trait, Set<PlanTrait> traits) {
        if (applies) {
            traits.add(trait);
        }
    }

    /** It goes back to the first of several equal rows for each such row of the outer side. */
    private static boolean isInnerSideOfAMergeJoin(JsonNode json, @Nullable JsonNode parent) {
        return parent != null && "Merge Join".equals(typeOf(parent)) && INNER.equals(relationshipOf(json));
    }

    /**
     * Statistics know columns, and neither what a subquery returns nor what a group or a window adds up to. The
     * estimate of a window leaves out the condition it stops at.
     */
    private static boolean isGuessed(JsonNode json) {
        String condition = Objects.requireNonNullElse(PostgresConditions.conditionOf(json), "");
        return GUESSED.contains(typeOf(json))
                || SUBQUERY.matcher(condition).find()
                || json.has(RUN_CONDITION)
                || filtersWhatWasComputed(json);
    }

    /** A filter on a column itself would sit in the scan below. */
    private static boolean filtersWhatWasComputed(JsonNode json) {
        return json.has(FILTER) && Set.of("Aggregate", "Subquery Scan").contains(typeOf(json));
    }

    /** In any of its processes. */
    private static boolean hasSpilled(JsonNode json) {
        return Stream.concat(Stream.of(json), elements(json.path("Workers"))).anyMatch(PostgresPlanTree::spilled);
    }

    private static boolean spilled(JsonNode json) {
        return "Disk".equals(text(json, "Sort Space Type"))
                || moreThanOne(number(json, "Hash Batches"))
                || moreThanOne(number(json, "HashAgg Batches"));
    }

    private static String operation(JsonNode json) {
        String type = typeOf(json);
        if ("ModifyTable".equals(type)) {
            return Objects.requireNonNullElse(text(json, "Operation"), type);
        }
        return isParallel(json) ? "Parallel " + type : type;
    }

    /** {@code schema.table alias using index}, as far as the step has them. */
    private static @Nullable String target(JsonNode json) {
        String alias = text(json, "Alias");
        String index = text(json, "Index Name");
        String name = Stream.of("Relation Name", "CTE Name", "Function Name")
                .map(property -> text(json, property))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(alias);
        if (name == null) {
            return index;
        }
        String schema = text(json, "Schema");
        return (schema == null ? "" : schema + ".")
                + name
                + (alias == null || alias.equals(name) ? "" : " " + alias)
                + (index == null ? "" : " using " + index);
    }

    private static @Nullable Table tableOf(JsonNode json) {
        String schema = text(json, "Schema");
        String name = text(json, "Relation Name");
        return schema == null || name == null ? null : new Table(schema, name);
    }

    private static boolean isFullScan(JsonNode json) {
        return "Seq Scan".equals(typeOf(json));
    }

    private static boolean isParallel(JsonNode json) {
        return json.path("Parallel Aware").booleanValue(false);
    }

    private static boolean moreThanOne(@Nullable Double value) {
        return value != null && value > 1;
    }
}
