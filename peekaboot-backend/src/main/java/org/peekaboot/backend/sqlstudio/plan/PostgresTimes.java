package org.peekaboot.backend.sqlstudio.plan;

import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.INIT_PLAN;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.children;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.isGather;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.loopsOf;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.steps;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * How long the steps of PostgreSQL's plan took by the clock. PostgreSQL gives the average of a step's loops, and
 * counts each parallel process as a loop although they work at the same time.
 */
@SuppressWarnings("PMD.LooseCoupling") // two steps can be equal, so the maps have to go by identity
final class PostgresTimes {

    private static final Pattern NUMBERED_RESULTS = Pattern.compile("\\(returns ([$\\d, ]+)\\)$");
    private static final Pattern LITERAL = Pattern.compile("'[^']*'");

    private final JsonNode plan;
    private final IdentityHashMap<JsonNode, Double> elapsed = new IdentityHashMap<>();

    /** Time of a subquery that hangs elsewhere in the tree and runs when this step first asks for its result. */
    private final IdentityHashMap<JsonNode, Double> spentReading = new IdentityHashMap<>();

    private boolean everyReaderIsKnown = true;

    PostgresTimes(JsonNode plan) {
        this.plan = plan;
        measure(plan, 1, 1);
        steps(plan).forEach(this::placeSubqueries);
    }

    /** Its children's time included; null where the plan has no times. */
    @Nullable
    Double elapsed(JsonNode step) {
        return elapsed.get(step);
    }

    /** Without the time of any other step; null for all steps where one of these cannot be told. */
    @Nullable
    Double own(JsonNode step) {
        Double total = elapsed.get(step);
        if (total == null || !everyReaderIsKnown) {
            return null;
        }
        double inside = children(step)
                .filter(child -> !isRunByItsReader(child))
                .mapToDouble(this::elapsedOrZero)
                .sum();
        return Math.max(0, total - inside - spentReading.getOrDefault(step, 0.0));
    }

    /** {@code gathers}: how often the {@code processes} the step runs in were started. */
    private void measure(JsonNode step, double gathers, double processes) {
        double loops = loopsOf(step);
        Double average = PostgresJson.number(step, "Actual Total Time");
        if (average != null) {
            // a step that only some of the processes ran has fewer loops than there are processes
            elapsed.put(step, average * loops / Math.max(1, Math.min(processes, loops / gathers)));
        }
        children(step).forEach(child -> {
            if (isGather(step) && loops > 0 && !isRunByItsReader(child)) {
                measure(child, loops, loopsOf(child) / loops);
            } else {
                measure(child, gathers, processes);
            }
        });
    }

    private void placeSubqueries(JsonNode step) {
        children(step)
                .filter(child -> isRunByItsReader(child) && elapsedOrZero(child) > 0)
                .forEach(subquery -> {
                    List<JsonNode> readers = PostgresJson.commonTableOf(subquery) == null
                            ? readersBelow(step, subquery)
                            : scansOf(subquery);
                    if (readers.size() == 1) {
                        spentReading.merge(readers.getFirst(), elapsedOrZero(subquery), Double::sum);
                    } else {
                        everyReaderIsKnown = false;
                    }
                });
    }

    /** The lowest steps that name the subquery's result; the ones above them get it from there. */
    private static List<JsonNode> readersBelow(JsonNode step, JsonNode subquery) {
        if (step.equals(subquery) || loopsOf(step) == 0) {
            return List.of();
        }
        List<JsonNode> readers = new ArrayList<>();
        children(step).forEach(child -> readers.addAll(readersBelow(child, subquery)));
        if (readers.isEmpty()) {
            Predicate<String> result = namesTheResultOf(subquery);
            return PostgresJson.says(step, result) ? List.of(step) : List.of();
        }
        // computes what its processes need before it starts them
        return isGather(step) ? List.of(step) : readers;
    }

    /**
     * {@code InitPlan expr_1} is read as {@code (InitPlan expr_1).col1}, and up to PostgreSQL 16
     * {@code InitPlan 1 (returns $0)} as {@code $0}.
     */
    private static Predicate<String> namesTheResultOf(JsonNode subquery) {
        String name = PostgresJson.subplanNameOf(subquery);
        Matcher numbers = NUMBERED_RESULTS.matcher(name);
        if (!numbers.find()) {
            return text -> text.contains("(" + name + ").");
        }
        Pattern result = Pattern.compile(
                "(?<![\\w$])\\$(?:" + numbers.group(1).replaceAll("[$ ]", "").replace(',', '|') + ")(?!\\d)");
        return text -> result.matcher(LITERAL.matcher(text).replaceAll("")).find();
    }

    private List<JsonNode> scansOf(JsonNode commonTable) {
        String name = PostgresJson.commonTableOf(commonTable);
        long namesakes = steps(plan)
                .filter(step -> name.equals(PostgresJson.commonTableOf(step)))
                .count();
        if (namesakes > 1) {
            return List.of();
        }
        return steps(plan)
                .filter(step -> PostgresJson.CTE_SCAN.equals(PostgresJson.typeOf(step))
                        && name.equals(PostgresJson.text(step, PostgresJson.CTE_NAME))
                        && loopsOf(step) > 0)
                .toList();
    }

    private static boolean isRunByItsReader(JsonNode step) {
        return INIT_PLAN.equals(PostgresJson.relationshipOf(step));
    }

    private double elapsedOrZero(JsonNode step) {
        return elapsed.getOrDefault(step, 0.0);
    }
}
