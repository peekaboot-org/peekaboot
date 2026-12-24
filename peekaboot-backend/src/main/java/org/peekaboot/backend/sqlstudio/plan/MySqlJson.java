package org.peekaboot.backend.sqlstudio.plan;

import static org.peekaboot.backend.sqlstudio.plan.PlanJson.elements;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.isTrue;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.number;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.text;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Access to the steps of MySQL's JSON plan, format version 2, by the names it uses. */
final class MySqlJson {

    static final String LOOKUP_CONDITION = "lookup_condition";
    static final String PUSHED_CONDITION = "pushed_index_condition";
    static final String RANGES = "ranges";

    private static final List<String> CONDITIONS = List.of(
            "condition",
            "hash_condition",
            "extra_condition",
            LOOKUP_CONDITION,
            RANGES,
            PUSHED_CONDITION,
            "zero_rows_cause");

    /** These leave out the table of the columns, which is the step's own. */
    private static final List<String> INDEX_CONDITIONS = List.of(LOOKUP_CONDITION, RANGES);

    /** Nobody analyzes their tables, and an index on them is not the developer's to add. */
    private static final Set<String> SYSTEM_SCHEMAS =
            Set.of("mysql", "performance_schema", "information_schema", "sys");

    private static final String HEADING = "Select #";

    private MySqlJson() {}

    static String accessTypeOf(JsonNode step) {
        return Objects.requireNonNullElse(text(step, "access_type"), "");
    }

    static String operationOf(JsonNode step) {
        return Objects.requireNonNullElse(text(step, "operation"), "Step");
    }

    static double loopsOf(JsonNode step) {
        Double loops = number(step, "actual_loops");
        return loops == null ? 0 : loops;
    }

    /** What the step reads its rows from. */
    static List<JsonNode> inputsOf(JsonNode step) {
        return elements(step.path("inputs"))
                .filter(input -> !isTrue(input, "subquery"))
                .toList();
    }

    /** The subqueries the step may run itself, which its condition names. */
    static List<JsonNode> subqueriesOf(JsonNode step) {
        return elements(step.path("inputs"))
                .filter(input -> isTrue(input, "subquery"))
                .toList();
    }

    /** The subqueries in the select list of a select, shown with the last of its steps. */
    static List<JsonNode> selectListOf(JsonNode step) {
        return elements(step.path("inputs_from_select_list")).toList();
    }

    /** The step and all below it. */
    static Stream<JsonNode> steps(JsonNode step) {
        return Stream.concat(
                Stream.of(step),
                Stream.concat(elements(step.path("inputs")), selectListOf(step).stream())
                        .flatMap(MySqlJson::steps));
    }

    /** Everything the step compares, in MySQL's words. */
    static Stream<String> conditionsOf(JsonNode step) {
        return textsOf(step, CONDITIONS);
    }

    static Stream<MySqlCondition> readConditionsOf(JsonNode step, Set<String> tables) {
        return Stream.concat(
                textsOf(step, INDEX_CONDITIONS).map(condition -> MySqlCondition.onAnIndex(condition, tables)),
                textsOf(
                                step,
                                CONDITIONS.stream()
                                        .filter(name -> !INDEX_CONDITIONS.contains(name))
                                        .toList())
                        .map(condition -> MySqlCondition.of(condition, tables)));
    }

    private static Stream<String> textsOf(JsonNode step, List<String> properties) {
        return properties.stream()
                .map(step::path)
                .flatMap(condition -> Stream.concat(Stream.of(condition), elements(condition)))
                .filter(JsonNode::isString)
                .map(JsonNode::stringValue);
    }

    /** What the conditions call the table by. */
    static @Nullable String nameOf(JsonNode step) {
        String alias = text(step, "alias");
        return alias == null ? text(step, "table_name") : alias;
    }

    /** Whether it reads a table of the application's, not a derived or temporary one. */
    static boolean readsATable(JsonNode step) {
        String schema = text(step, "schema_name");
        return schema != null && !SYSTEM_SCHEMAS.contains(schema);
    }

    /** {@code (select #2)}, as other steps refer to the subquery; null for a step that is none. */
    static @Nullable String mentionOf(JsonNode subquery) {
        String heading = text(subquery, "heading");
        return heading == null || !heading.startsWith(HEADING)
                ? null
                : "(select #" + heading.substring(HEADING.length()).split(" ", 2)[0] + ")";
    }
}
