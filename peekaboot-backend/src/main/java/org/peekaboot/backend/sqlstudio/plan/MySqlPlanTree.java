package org.peekaboot.backend.sqlstudio.plan;

import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.accessTypeOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.inputsOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.loopsOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.operationOf;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.isTrue;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.number;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.text;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.times;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Turns the plan MySQL wrote as JSON into the shared words. */
final class MySqlPlanTree {

    private static final String JOIN = "join";
    private static final String FILTER = "filter";
    private static final String ESTIMATED_ROWS = "estimated_rows";
    private static final String PRINTED_ELSEWHERE = " (query plan printed elsewhere)";

    /** The ways to read an index whose rows MySQL counts in the index or in its statistics. */
    private static final Set<String> COUNTED_ACCESS = Set.of("index_scan", "index_range_scan", "index_lookup");

    private final boolean timings;
    private final MySqlQuery query;
    private final MySqlTimes times;
    private final MySqlJoins joins;
    private int nextId;

    /**
     * What the steps above mean for a step.
     *
     * @param repeated whether a nested loop, or a subquery run for each row, may run it many times
     * @param expectedPasses how often it is expected to run then, null where that is not known
     * @param loops how often it runs, by MySQL's guesses too
     * @param loopsOfSelect how often the select it belongs to runs. A table kept in there is filled again only then
     * @param mayStopEarly whether not all its rows may be asked for
     * @param filter the highest of the filters right above it, null where there is none
     */
    private record Above(
            boolean repeated,
            @Nullable Double expectedPasses,
            Bounds loops,
            Bounds loopsOfSelect,
            boolean mayStopEarly,
            @Nullable JsonNode filter) {

        private static final Above NOTHING = new Above(false, null, Bounds.exactly(1), Bounds.exactly(1), false, null);

        Above mayStopEarly(boolean may) {
            return new Above(repeated, expectedPasses, loops, loopsOfSelect, may, filter);
        }

        Above repeated(@Nullable Double passes, Bounds newLoops) {
            return new Above(true, passes, newLoops, loopsOfSelect, mayStopEarly, filter);
        }

        Above inASelectOfItsOwn() {
            return new Above(repeated, expectedPasses, loops, loops, mayStopEarly, filter);
        }

        /** MySQL does not say whether the rows depend on a row outside of the select, and are kept for that one only. */
        Above kept() {
            Bounds fillings = new Bounds(Math.min(1, loopsOfSelect.atLeast()), loopsOfSelect.atMost());
            return new Above(repeated, null, fillings, loopsOfSelect, mayStopEarly, filter);
        }

        Above below(JsonNode step) {
            JsonNode highest = filter == null ? step : filter;
            return new Above(
                    repeated,
                    expectedPasses,
                    loops,
                    loopsOfSelect,
                    mayStopEarly,
                    FILTER.equals(accessTypeOf(step)) ? highest : null);
        }
    }

    private MySqlPlanTree(JsonNode plan, String query, String sql, boolean timings) {
        this.timings = timings;
        this.query = new MySqlQuery(query);
        this.times = new MySqlTimes(plan, this.query, sql);
        this.joins = new MySqlJoins(plan);
    }

    /** {@code sql}: the statement as it was written, {@code query} as MySQL has it beside the plan. */
    static PlanNode of(JsonNode plan, String query, String sql, boolean timings) {
        return new MySqlPlanTree(plan, query, sql, timings).node(plan, Above.NOTHING);
    }

    private PlanNode node(JsonNode step, Above above) {
        int id = nextId;
        nextId++;
        List<PlanNode> children = new ArrayList<>();
        List<JsonNode> inputs = inputsOf(step);
        for (int i = 0; i < inputs.size(); i++) {
            children.add(node(inputs.get(i), aboveInput(step, i, above)));
        }
        for (JsonNode subquery : MySqlJson.subqueriesOf(step)) {
            children.add(node(
                    subquery,
                    aboveSubquery(
                            subquery,
                            passesInACondition(subquery, step, above),
                            loopsInACondition(subquery, step, above))));
        }
        for (JsonNode subquery : MySqlJson.selectListOf(step)) {
            children.add(node(
                    subquery,
                    aboveSubquery(
                            subquery,
                            passesInASelectList(subquery, step, above),
                            loopsInASelectList(subquery, step, above))));
        }
        // a step that never ran has no loops
        Double loops = timings ? Double.valueOf(loopsOf(step)) : null;
        return new PlanNode(
                id,
                operation(step),
                target(step),
                condition(step),
                times(number(step, ESTIMATED_ROWS), loops == null || loops == 0 ? Double.valueOf(1) : loops),
                loops == null ? null : actualRows(step, loops),
                loops,
                number(step, "estimated_total_cost"),
                times.elapsed(step),
                times.own(step),
                isFullScan(step) ? fullScan(step, above) : null,
                groupsInATemporaryTable(step) ? collectedRows(step, above) : null,
                traits(step, above),
                List.copyOf(children));
    }

    /** MySQL gives the average of the loops. */
    private static Double actualRows(JsonNode step, double loops) {
        Double rows = number(step, "actual_rows");
        return rows == null ? Double.valueOf(0) : Double.valueOf(Math.rint(rows * loops));
    }

    private Above aboveInput(JsonNode parent, int position, Above above) {
        Above next = above.below(parent);
        Above input =
                switch (accessTypeOf(parent)) {
                    // filled once, or for each row a lateral table depends on
                    case "materialize" -> parent.has("cache_invalidators") ? next.inASelectOfItsOwn() : next.kept();
                    case JOIN -> position > 0 && isNestedLoop(parent) ? innerSide(parent, next) : next;
                    default -> next;
                };
        return input.mayStopEarly(mayStopEarly(parent, position, above.mayStopEarly()));
    }

    private Above innerSide(JsonNode join, Above above) {
        JsonNode outer = inputsOf(join).getFirst();
        return above.repeated(passesFor(outer, above), rowsInAllLoops(outer, above));
    }

    /** Whether {@code parent} may leave rows of this input unread, where its own rows may be left or not. */
    private static boolean mayStopEarly(JsonNode parent, int position, boolean above) {
        return switch (accessTypeOf(parent)) {
            // MySQL stops reading an index once the shorter one has no more rows to compare
            case "limit", "rowid_intersection" -> true;
            case "sort", "temp_table_aggregate" -> false;
            case "aggregate" -> above && isTrue(parent, "group_by");
            case "materialize" -> hasALimitedSize(inputsOf(parent).get(position));
            case JOIN -> position == 0 ? above : innerSideMayStopEarly(parent, above);
            default -> above;
        };
    }

    private static boolean innerSideMayStopEarly(JsonNode join, boolean above) {
        return !"hash".equals(text(join, "join_algorithm"))
                && (above || (isNestedLoop(join) && stopsAtTheFirstMatch(join)));
    }

    /** The temporary table of a DISTINCT with a limit is full at that many rows. */
    private static boolean hasALimitedSize(JsonNode input) {
        return Objects.requireNonNullElse(text(input, "heading"), "").startsWith("Limit table size");
    }

    private static boolean stopsAtTheFirstMatch(JsonNode join) {
        String type = text(join, "join_type");
        return "semijoin".equals(type) || "antijoin".equals(type);
    }

    /** A comparison may be content with its first rows. */
    private static Above aboveSubquery(JsonNode subquery, @Nullable Double passes, Bounds loops) {
        Above once = Above.NOTHING.mayStopEarly(true);
        return isTrue(subquery, "cacheable")
                ? once
                : once.repeated(passes, loops).inASelectOfItsOwn();
    }

    private @Nullable Double passesInACondition(JsonNode subquery, JsonNode step, Above above) {
        return decidesAlone(subquery, step) ? passesFor(inputsOf(step).getFirst(), above) : null;
    }

    private static Bounds loopsInACondition(JsonNode subquery, JsonNode step, Above above) {
        if (!FILTER.equals(accessTypeOf(step))) {
            return Bounds.UNKNOWN;
        }
        Bounds loops = rowsInAllLoops(inputsOf(step).getFirst(), above);
        return decidesAlone(subquery, step) ? loops : loops.orLess();
    }

    /** Not where another part of the condition may decide first, or where a lookup below has its value for all rows. */
    private static boolean decidesAlone(JsonNode subquery, JsonNode step) {
        String condition = Objects.requireNonNullElse(condition(step), "");
        boolean isWholeCondition = FILTER.equals(accessTypeOf(step))
                && !condition.contains(" and ")
                && !condition.contains(" or ")
                && !MySqlQuery.mayBeSkippedIn(condition);
        return isWholeCondition && !isUsedBelow(subquery, step);
    }

    private static boolean isUsedBelow(JsonNode subquery, JsonNode step) {
        String mention = MySqlJson.mentionOf(subquery);
        return mention != null
                && inputsOf(step).stream().anyMatch(input -> operationOf(input).contains(mention));
    }

    private @Nullable Double passesInASelectList(JsonNode subquery, JsonNode step, Above above) {
        return isAColumn(subquery) ? passesFor(step, above) : null;
    }

    /** Below a grouping it runs for the rows that go into the groups, and the step has the groups. */
    private Bounds loopsInASelectList(JsonNode subquery, JsonNode step, Above above) {
        if (groups(step)) {
            return Bounds.UNKNOWN;
        }
        Bounds loops = rowsInAllLoops(step, above);
        return isAColumn(subquery) ? loops : loops.orLess();
    }

    private boolean isAColumn(JsonNode subquery) {
        String mention = MySqlJson.mentionOf(subquery);
        return mention != null && query.isAColumn(mention);
    }

    private static boolean groups(JsonNode step) {
        return Set.of("aggregate", "temp_table_aggregate").contains(accessTypeOf(step))
                || isTrue(step, "deduplication")
                || (!"materialize".equals(accessTypeOf(step))
                        && inputsOf(step).stream().anyMatch(MySqlPlanTree::groups));
    }

    /** One pass for each row of {@code driving}, in every pass of the step itself. */
    private @Nullable Double passesFor(JsonNode driving, Above above) {
        Double rows = above.mayStopEarly() ? null : expectedRows(driving);
        return above.repeated() ? times(rows, above.expectedPasses()) : rows;
    }

    private static Bounds rowsInAllLoops(JsonNode step, Above above) {
        return rowsInAllLoops(step, restsOnNothing(step, above.mayStopEarly()), above);
    }

    /** The rows MySQL expects of {@code step}, by its guesses too. Without any idea it expects 0, else at least 1. */
    private static Bounds rowsInAllLoops(JsonNode step, boolean restsOnNothing, Above above) {
        Double rows = number(step, ESTIMATED_ROWS);
        Bounds inAllLoops = above.loops().times(restsOnNothing || rows == null || rows == 0 ? null : rows);
        return above.mayStopEarly() ? inAllLoops.orLess() : inAllLoops;
    }

    /** Whether the rows come from a source of which MySQL says nothing, or from an index it expects too few rows of. */
    private static boolean restsOnNothing(JsonNode step, boolean mayStopEarly) {
        if (isTrue(step, "recursive")
                || "materialized_table_function".equals(accessTypeOf(step))
                || isCutToALimit(step, mayStopEarly)) {
            return true;
        }
        List<JsonNode> inputs = inputsOf(step);
        return IntStream.range(0, inputs.size())
                .anyMatch(i -> restsOnNothing(
                        inputs.get(i), mayStopEarly(step, i, mayStopEarly) && !getsAllItAsksFor(step, inputs.get(i))));
    }

    /** No condition drops a row between a limit and an index right below it. */
    private static boolean getsAllItAsksFor(JsonNode step, JsonNode input) {
        return Set.of("limit", "materialize").contains(accessTypeOf(step)) && "index".equals(accessTypeOf(input));
    }

    /** Null where MySQL guesses. */
    private @Nullable Double expectedRows(JsonNode step) {
        return restsOnStatistics(step) ? number(step, ESTIMATED_ROWS) : null;
    }

    /**
     * MySQL has no statistics on a condition without an index, and takes a fixed share. For a lookup with another
     * step's values it takes the average of the index, whichever these are.
     */
    private boolean restsOnStatistics(JsonNode step) {
        return switch (accessTypeOf(step)) {
            case "table" -> MySqlJson.readsATable(step);
            case "index" -> countsInTheIndex(step);
            case "sort", "invalidate_materialized_tables" -> inputsRestOnStatistics(step);
            case JOIN -> pairsEveryMatch(step) && inputsRestOnStatistics(step);
            default -> false;
        };
    }

    private boolean countsInTheIndex(JsonNode step) {
        return MySqlJson.readsATable(step)
                && COUNTED_ACCESS.contains(Objects.requireNonNullElse(text(step, "index_access_type"), ""))
                && !step.has(MySqlJson.PUSHED_CONDITION)
                && !joins.namesAnotherStep(step);
    }

    private boolean inputsRestOnStatistics(JsonNode step) {
        return inputsOf(step).stream().allMatch(this::restsOnStatistics);
    }

    private static boolean pairsEveryMatch(JsonNode join) {
        return isNestedLoop(join) && !stopsAtTheFirstMatch(join);
    }

    private static boolean isNestedLoop(JsonNode join) {
        return "nested_loop".equals(text(join, "join_algorithm"));
    }

    private static boolean isFullScan(JsonNode step) {
        return "table".equals(accessTypeOf(step)) && MySqlJson.readsATable(step);
    }

    /** What the filters above the scan leave is only known once they ran. */
    private FullScan fullScan(JsonNode scan, Above above) {
        JsonNode last = above.filter() == null ? scan : above.filter();
        if (timings) {
            return new FullScan(
                    number(scan, "actual_rows"),
                    null,
                    number(last, "actual_rows"),
                    above.repeated() ? Double.valueOf(loopsOf(scan)) : null);
        }
        Double rows = number(scan, ESTIMATED_ROWS);
        return new FullScan(
                above.mayStopEarly() ? null : rows, rows, above.filter() == null ? rows : null, above.expectedPasses());
    }

    /** The rows of its input. The step's own are the groups that are left of them. */
    private Bounds collectedRows(JsonNode step, Above above) {
        JsonNode input = inputsOf(step).getFirst();
        if (timings) {
            return Bounds.exactly(actualRows(input, loopsOf(input)));
        }
        Above aboveInput = aboveInput(step, 0, above);
        return rowsInAllLoops(
                input.has(ESTIMATED_ROWS) ? input : step, restsOnNothing(step, above.mayStopEarly()), aboveInput);
    }

    private Set<PlanTrait> traits(JsonNode step, Above above) {
        Set<PlanTrait> traits = EnumSet.noneOf(PlanTrait.class);
        if (JOIN.equals(accessTypeOf(step)) && pairsEverything(step, above)) {
            traits.add(PlanTrait.JOIN_WITHOUT_CONDITION);
        }
        if (groupsInATemporaryTable(step)) {
            traits.add(PlanTrait.TEMPORARY_TABLE);
        }
        if (above.mayStopEarly()) {
            traits.add(PlanTrait.MAY_STOP_EARLY);
        }
        if (!restsOnStatistics(step) || isCutToALimit(step, above.mayStopEarly())) {
            traits.add(PlanTrait.ESTIMATE_IS_A_GUESS);
        }
        return Set.copyOf(traits);
    }

    /** MySQL guesses how much of a whole index gives the rows asked for. A lookup or a range keeps its own number. */
    private static boolean isCutToALimit(JsonNode step, boolean mayStopEarly) {
        return mayStopEarly && "index_scan".equals(text(step, "index_access_type"));
    }

    private boolean pairsEverything(JsonNode join, Above above) {
        List<JsonNode> sides = inputsOf(join);
        return sides.size() == 2
                && hasSeveralRows(sides.getFirst(), aboveInput(join, 0, above))
                && hasSeveralRows(sides.getLast(), aboveInput(join, 1, above))
                && joins.pairsEverything(join, sides.getFirst(), sides.getLast());
    }

    private boolean hasSeveralRows(JsonNode side, Above above) {
        boolean counted = timings && !above.mayStopEarly();
        Double rows = counted ? number(side, "actual_rows") : expectedRows(side);
        return rows != null && rows > 1;
    }

    /** Not for a union, and not where the rows come from a derived or a system table, which cannot get an index. */
    private static boolean groupsInATemporaryTable(JsonNode step) {
        boolean groups = "temp_table_aggregate".equals(accessTypeOf(step))
                || (isTrue(step, "temp_table") && isTrue(step, "deduplication"));
        return groups && inputsOf(step).stream().allMatch(MySqlPlanTree::readsOnlyTables);
    }

    private static boolean readsOnlyTables(JsonNode step) {
        return (!step.has("table_name") || MySqlJson.readsATable(step))
                && inputsOf(step).stream().allMatch(MySqlPlanTree::readsOnlyTables);
    }

    /** Without what the target and the condition say: {@code Table scan on big}, {@code Filter: (big.amount = 5)}. */
    private static String operation(JsonNode step) {
        String operation = operationOf(step);
        if (operation.endsWith(PRINTED_ELSEWHERE)) {
            return operation;
        }
        if ("limit".equals(accessTypeOf(step))) {
            return operation;
        }
        Stream<String> details = Stream.of(": ", " (");
        if (step.has("table_name")) {
            details = Stream.concat(details, Stream.of(" on ", " into "));
        }
        int end = details.mapToInt(operation::indexOf)
                .filter(position -> position > 0)
                .min()
                .orElse(operation.length());
        return operation.substring(0, end);
    }

    /** {@code schema.table alias using index}, as far as the step has them. */
    private static @Nullable String target(JsonNode step) {
        String table = text(step, "table_name");
        if (table == null) {
            return null;
        }
        String schema = text(step, "schema_name");
        String alias = text(step, "alias");
        String index = text(step, "index_name");
        return (schema == null ? "" : schema + ".")
                + table
                + (alias == null || alias.equals(table) ? "" : " " + alias)
                + (index == null ? "" : " using " + index);
    }

    private static @Nullable String condition(JsonNode step) {
        String condition = MySqlJson.conditionsOf(step).distinct().collect(Collectors.joining(" and "));
        return condition.isEmpty() ? null : condition;
    }
}
