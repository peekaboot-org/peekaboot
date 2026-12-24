package org.peekaboot.backend.sqlstudio.plan;

import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.LOOKUP_CONDITION;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.PUSHED_CONDITION;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.RANGES;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.accessTypeOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.conditionsOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.mentionOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.nameOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.readConditionsOf;
import static org.peekaboot.backend.sqlstudio.plan.MySqlJson.steps;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.text;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/**
 * Which tables of a plan are compared with each other, directly, over others or with a constant each. MySQL often shows
 * the condition of a join at another step, and {@code a.x = b.x and a.x = 5} as {@code 5} on both sides.
 */
final class MySqlJoins {

    private static final Pattern MENTION = Pattern.compile("\\(select #\\d+\\)");

    /** What every table held to a constant is compared with; no table's name, as a table has one. */
    private static final String A_CONSTANT = "";

    private static final Set<String> KEEPS_PAIRS = Set.of("inner join", "left join");

    private final Set<String> tables;

    /** Leads from each table, subquery and {@link #A_CONSTANT} to another one it is compared with, and in the end to the same. */
    private final Map<String, String> comparedWith = new HashMap<>();

    private final boolean everyLinkIsShown;

    MySqlJoins(JsonNode plan) {
        this.tables = tablesIn(plan);
        Set<String> subqueries = new HashSet<>();
        steps(plan).forEach(step -> {
            link(namesIn(step));
            String subquery = mentionOf(step);
            if (subquery != null) {
                subqueries.add(subquery);
                steps(step).map(this::namesIn).forEach(names -> link(with(names, subquery)));
            }
        });
        this.everyLinkIsShown = steps(plan)
                .noneMatch(step -> takesValuesUnseen(step)
                        || namesIn(step).stream()
                                .anyMatch(name -> MENTION.matcher(name).matches() && !subqueries.contains(name)));
    }

    /** Whether it pairs all rows of two sides with several each, and nothing in the plan says otherwise. */
    boolean pairsEverything(JsonNode join, JsonNode left, JsonNode right) {
        return givesAllPairs(join) && everyLinkIsShown && areUnrelated(left, right);
    }

    private static boolean givesAllPairs(JsonNode join) {
        return KEEPS_PAIRS.contains(Objects.requireNonNullElse(text(join, "join_type"), ""))
                && conditionsOf(join).findAny().isEmpty();
    }

    /** Whether the condition of a lookup takes a value from another step. */
    boolean namesAnotherStep(JsonNode lookup) {
        String condition = Objects.requireNonNullElse(text(lookup, LOOKUP_CONDITION), "");
        return MENTION.matcher(condition).find()
                || !MySqlCondition.onAnIndex(condition, tables).named().isEmpty();
    }

    private boolean areUnrelated(JsonNode left, JsonNode right) {
        Set<String> leftGroups = groupsOf(left);
        Set<String> rightGroups = groupsOf(right);
        return !leftGroups.isEmpty()
                && !rightGroups.isEmpty()
                && leftGroups.stream().noneMatch(rightGroups::contains);
    }

    private Set<String> groupsOf(JsonNode side) {
        return tablesIn(side).stream().map(this::groupOf).collect(Collectors.toSet());
    }

    private static Set<String> tablesIn(JsonNode plan) {
        return steps(plan).map(MySqlJson::nameOf).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    /** The plan does not show what a lateral table or JSON_TABLE takes from the other tables. */
    private static boolean takesValuesUnseen(JsonNode step) {
        return step.has("cache_invalidators") || "materialized_table_function".equals(accessTypeOf(step));
    }

    private void link(Set<String> names) {
        String first = null;
        for (String name : names) {
            String group = groupOf(name);
            if (first == null) {
                first = group;
            } else if (!first.equals(group)) {
                comparedWith.put(group, first);
            }
        }
    }

    private String groupOf(String name) {
        String group = name;
        String next = comparedWith.get(group);
        while (next != null) {
            group = next;
            next = comparedWith.get(group);
        }
        return group;
    }

    /** The tables and subqueries the step compares, and {@link #A_CONSTANT}. */
    private Set<String> namesIn(JsonNode step) {
        Set<String> names = new HashSet<>();
        readConditionsOf(step, tables).forEach(condition -> {
            names.addAll(condition.named());
            if (condition.holdsToAConstant()) {
                names.add(A_CONSTANT);
            }
        });
        conditionsOf(step)
                .flatMap(condition -> MENTION.matcher(condition).results())
                .map(MatchResult::group)
                .forEach(names::add);
        String own = nameOf(step);
        // the conditions of an index leave out the table it belongs to
        if (own != null && (step.has(LOOKUP_CONDITION) || step.has(RANGES) || step.has(PUSHED_CONDITION))) {
            names.add(own);
        }
        return names;
    }

    private static Set<String> with(Set<String> names, String another) {
        Set<String> all = new HashSet<>(names);
        all.add(another);
        return all;
    }
}
