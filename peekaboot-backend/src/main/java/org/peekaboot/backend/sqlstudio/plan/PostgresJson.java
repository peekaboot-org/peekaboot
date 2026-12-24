package org.peekaboot.backend.sqlstudio.plan;

import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

/** Access to the steps of PostgreSQL's JSON plan by the names it uses. */
final class PostgresJson {

    static final String NESTED_LOOP = "Nested Loop";
    static final String CTE_SCAN = "CTE Scan";
    static final String CTE_NAME = "CTE Name";
    static final String FILTER = "Filter";
    static final String JOIN_FILTER = "Join Filter";
    static final String INIT_PLAN = "InitPlan";
    static final String SUB_PLAN = "SubPlan";
    static final String INNER = "Inner";
    static final String OUTER = "Outer";

    private static final String CTE_PREFIX = "CTE ";

    private PostgresJson() {}

    static String typeOf(JsonNode step) {
        return Objects.requireNonNullElse(text(step, "Node Type"), "Step");
    }

    static String relationshipOf(JsonNode step) {
        return Objects.requireNonNullElse(text(step, "Parent Relationship"), "");
    }

    static String subplanNameOf(JsonNode step) {
        return Objects.requireNonNullElse(text(step, "Subplan Name"), "");
    }

    /** The name of the common table expression the step computes, null for any other step. */
    static @Nullable String commonTableOf(JsonNode step) {
        String name = subplanNameOf(step);
        return name.startsWith(CTE_PREFIX) ? name.substring(CTE_PREFIX.length()) : null;
    }

    /** Whether it starts the parallel processes and collects their rows. */
    static boolean isGather(JsonNode step) {
        return typeOf(step).startsWith("Gather");
    }

    static double loopsOf(JsonNode step) {
        Double loops = number(step, "Actual Loops");
        return loops == null ? 0 : loops;
    }

    static @Nullable Double number(JsonNode step, String property) {
        JsonNode value = step.path(property);
        return value.isNumber() ? Double.valueOf(value.doubleValue()) : null;
    }

    static @Nullable String text(JsonNode step, String property) {
        JsonNode value = step.path(property);
        return value.isString() ? value.stringValue() : null;
    }

    static Stream<JsonNode> children(JsonNode step) {
        return elements(step.path("Plans"));
    }

    static JsonNode childOf(JsonNode step, String relationship) {
        return children(step)
                .filter(child -> relationship.equals(relationshipOf(child)))
                .findFirst()
                .orElseGet(MissingNode::getInstance);
    }

    /** The step and all below it. */
    static Stream<JsonNode> steps(JsonNode step) {
        return Stream.concat(Stream.of(step), children(step).flatMap(PostgresJson::steps));
    }

    /** Everything the step says in words, its lists included. */
    static Stream<String> texts(JsonNode step) {
        return step.propertyStream()
                .filter(property -> !"Plans".equals(property.getKey()))
                .flatMap(property -> Stream.concat(Stream.of(property.getValue()), elements(property.getValue())))
                .filter(JsonNode::isString)
                .map(JsonNode::stringValue);
    }

    static boolean says(JsonNode step, Predicate<String> test) {
        return texts(step).anyMatch(test);
    }

    static Stream<JsonNode> elements(JsonNode array) {
        return array.isArray() ? StreamSupport.stream(array.spliterator(), false) : Stream.empty();
    }
}
