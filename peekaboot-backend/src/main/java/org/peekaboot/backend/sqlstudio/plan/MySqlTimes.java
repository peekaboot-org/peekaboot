package org.peekaboot.backend.sqlstudio.plan;

import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.loopsOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.mentionOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.operationOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.selectListOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.steps;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.elements;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.isTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * How long the steps of MySQL's plan took. MySQL gives the average of a step's loops, the steps it reads from included.
 * A subquery's time is in the step that runs it, which need not be the one it is shown with.
 */
final class MySqlTimes {

    private static final double ROUNDING_MS = 0.001;

    private final boolean ran;

    /** The subqueries of a select list that another step's work needs first, a sort's for one. */
    private final Map<String, JsonNode> neededEarly;

    private final boolean everyReaderIsKnown;
    private final double wholeMs;

    /** {@code sql}: the statement as it was written, {@code query} as MySQL has it beside the plan. */
    MySqlTimes(JsonNode plan, MySqlQuery query, String sql) {
        this.ran = plan.has("actual_loops");
        this.neededEarly = subqueriesNeededEarly(plan);
        this.everyReaderIsKnown =
                ran && showsAll(query, sql, plan) && steps(plan).allMatch(this::addsUp);
        this.wholeMs = total(plan);
    }

    /**
     * Its children's time included; null where the plan has no times. Also null where it would be more than the whole
     * statement took, as for a subquery that MySQL counts twice or runs while it plans.
     */
    @Nullable
    Double elapsed(JsonNode step) {
        double elapsed = total(step);
        return ran && elapsed <= wholeMs + ROUNDING_MS ? Double.valueOf(Math.min(elapsed, wholeMs)) : null;
    }

    /** Without the time of any other step; null for all steps where one of these cannot be told. */
    @Nullable
    Double own(JsonNode step) {
        return everyReaderIsKnown ? Double.valueOf(Math.max(0, total(step) - inside(step))) : null;
    }

    /** A select list is computed after the step it is shown with, and before the next one up. */
    private double total(JsonNode step) {
        return measured(step, "actual_last_row_ms") + timeOf(computedAfter(step));
    }

    private double inside(JsonNode step) {
        String operation = operationOf(step);
        List<JsonNode> early = neededEarly.entrySet().stream()
                .filter(subquery -> operation.contains(subquery.getKey()))
                .map(Map.Entry::getValue)
                .toList();
        return timeOf(elements(step.path("inputs")).toList()) + timeOf(computedAfter(step)) + timeOf(early);
    }

    private List<JsonNode> computedAfter(JsonNode step) {
        return selectListOf(step).stream()
                .filter(subquery -> !neededEarly.containsKey(mentionOf(subquery)))
                .toList();
    }

    private double timeOf(List<JsonNode> steps) {
        return steps.stream().mapToDouble(this::total).sum();
    }

    private static double measured(JsonNode step, String property) {
        Double average = PlanJson.number(step, property);
        return average == null ? 0 : average * loopsOf(step);
    }

    private static Map<String, JsonNode> subqueriesNeededEarly(JsonNode plan) {
        Map<String, JsonNode> needed = new HashMap<>();
        steps(plan).flatMap(step -> selectListOf(step).stream()).forEach(subquery -> {
            String mention = mentionOf(subquery);
            if (mention != null
                    && steps(plan).anyMatch(step -> operationOf(step).contains(mention))) {
                needed.put(mention, subquery);
            }
        });
        return needed;
    }

    /** MySQL runs some selects while it plans and shows only what they gave. Of others it leaves the steps out. */
    private static boolean showsAll(MySqlQuery query, String sql, JsonNode plan) {
        return query.hasAllSelectsOf(sql) && showsAllTableExpressions(query, plan) && showsAllValues(query, plan);
    }

    private static boolean showsAllTableExpressions(MySqlQuery query, JsonNode plan) {
        long filled = steps(plan)
                .filter(step -> isTrue(step, "cte") && loopsOf(step) > 0)
                .map(MySqlJson::operationOf)
                .distinct()
                .count();
        return query.tableExpressions() <= filled;
    }

    private static boolean showsAllValues(MySqlQuery query, JsonNode plan) {
        Set<String> shown =
                steps(plan).map(MySqlJson::mentionOf).filter(Objects::nonNull).collect(Collectors.toSet());
        return query.values().allMatch(shown::contains);
    }

    /** What a step contains cannot take longer than the step. If it does, it ran elsewhere too. */
    private boolean addsUp(JsonNode step) {
        return inside(step) <= total(step) + ROUNDING_MS
                && MySqlJson.subqueriesOf(step).stream().noneMatch(subquery -> ranWhilePlanning(subquery, step));
    }

    /** MySQL runs some while it plans. A step that runs one itself has no row before that is done. */
    private static boolean ranWhilePlanning(JsonNode subquery, JsonNode step) {
        return isTrue(subquery, "cacheable")
                && measured(subquery, "actual_last_row_ms") > measured(step, "actual_first_row_ms") + ROUNDING_MS;
    }
}
