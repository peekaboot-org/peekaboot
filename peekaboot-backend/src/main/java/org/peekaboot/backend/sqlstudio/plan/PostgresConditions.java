package org.peekaboot.backend.sqlstudio.plan;

import static org.peekaboot.backend.sqlstudio.plan.PlanJson.elements;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.number;
import static org.peekaboot.backend.sqlstudio.plan.PlanJson.text;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.FILTER;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.INNER;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.JOIN_FILTER;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.NESTED_LOOP;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.OUTER;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.says;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.steps;
import static org.peekaboot.backend.sqlstudio.plan.PostgresJson.typeOf;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.osslabz.jdbc.DatabaseProduct;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.text.SqlLexer;
import org.peekaboot.backend.text.SqlLexer.TokenType;
import tools.jackson.databind.JsonNode;

/** What the conditions of PostgreSQL's plan say about its joins. In doubt, a join has its condition. */
final class PostgresConditions {

    private static final String INDEX_CONDITION = "Index Cond";

    private static final List<String> CONDITIONS = List.of(
            INDEX_CONDITION,
            "Recheck Cond",
            "TID Cond",
            "Hash Cond",
            "Merge Cond",
            JOIN_FILTER,
            "One-Time Filter",
            FILTER);

    /** The plan does not always show what a function or a list of values takes from the other side. */
    private static final Set<String> MAY_BE_LATERAL = Set.of("Function Scan", "Table Function Scan", "Values Scan");

    private static final String IDENTIFIER = "(?:[\\w$]+|\"(?:[^\"]|\"\")+\")";
    private static final Pattern COLUMN = Pattern.compile(IDENTIFIER + "\\." + IDENTIFIER);

    private PostgresConditions() {}

    /** All conditions of the step in one text. */
    static @Nullable String conditionOf(JsonNode step) {
        String condition = conditions(step).collect(Collectors.joining(" and "));
        return condition.isEmpty() ? null : condition;
    }

    private static Stream<String> conditions(JsonNode step) {
        return CONDITIONS.stream().map(property -> text(step, property)).filter(Objects::nonNull);
    }

    /** Whether it is a nested loop that pairs all rows of two sides with several each, and no condition says otherwise. */
    static boolean pairsEverything(JsonNode join, JsonNode plan) {
        if (!NESTED_LOOP.equals(typeOf(join)) || join.has(JOIN_FILTER) || stopsAtTheFirstMatch(join)) {
            return false;
        }
        JsonNode outer = PostgresJson.childOf(join, OUTER);
        JsonNode inner = PostgresJson.childOf(join, INNER);
        return hasSeveralRows(outer)
                && hasSeveralRows(inner)
                && !mayDependOn(inner, outer)
                && !areComparedElsewhere(outer, inner, plan);
    }

    static boolean stopsAtTheFirstMatch(JsonNode join) {
        String type = text(join, "Join Type");
        return "Semi".equals(type)
                || "Anti".equals(type)
                || join.path("Inner Unique").booleanValue(false);
    }

    private static boolean hasSeveralRows(JsonNode step) {
        Double actual = number(step, "Actual Rows");
        Double rows = actual == null ? number(step, "Plan Rows") : actual;
        return rows != null && rows > 1;
    }

    /** Whether the inner side is, or may be, read anew for each outer row. */
    private static boolean mayDependOn(JsonNode inner, JsonNode outer) {
        // the planner never keeps rows that are good for one outer row only
        if ("Materialize".equals(typeOf(inner))) {
            return false;
        }
        Predicate<String> namesTheOuterSide = namesATableOf(outer);
        // a count or a constant has no table to name it by, and is shown in parentheses where it is used
        List<String> computed = steps(outer)
                .flatMap(step -> elements(step.path("Output")))
                .map(JsonNode::stringValue)
                .filter(output -> !COLUMN.matcher(output).matches())
                .map(output -> "(" + output + ")")
                .toList();
        Predicate<String> takesFromIt =
                text -> namesTheOuterSide.test(text) || computed.stream().anyMatch(text::contains);
        return steps(inner)
                .anyMatch(step ->
                        step.has(INDEX_CONDITION) || MAY_BE_LATERAL.contains(typeOf(step)) || says(step, takesFromIt));
    }

    /**
     * Whether both sides are held to the same value, which is what {@code a.x = b.x and a.x = 5} leaves of the join
     * condition, or are compared with the same third table.
     */
    private static boolean areComparedElsewhere(JsonNode outer, JsonNode inner, JsonNode plan) {
        Set<String> outerValues = comparedValues(outer);
        if (comparedValues(inner).stream().anyMatch(outerValues::contains)) {
            return true;
        }
        Predicate<String> outerTable = namesATableOf(outer);
        Predicate<String> innerTable = namesATableOf(inner);
        return steps(plan)
                .map(PostgresConditions::conditionOf)
                .filter(Objects::nonNull)
                .anyMatch(condition -> outerTable.test(condition) && innerTable.test(condition));
    }

    private static Set<String> comparedValues(JsonNode side) {
        return steps(side)
                .flatMap(PostgresConditions::conditions)
                .flatMap(condition -> sidesOfEqualities(condition).stream())
                .collect(Collectors.toSet());
    }

    private static Predicate<String> namesATableOf(JsonNode side) {
        List<Pattern> columns = steps(side)
                .map(step -> text(step, "Alias"))
                .filter(Objects::nonNull)
                .map(PostgresConditions::columnOf)
                .toList();
        return text -> columns.stream().anyMatch(column -> column.matcher(text).find());
    }

    /** A condition names a partitioned table without the number its partitions carry. */
    private static Pattern columnOf(String alias) {
        String table = Pattern.quote(alias.replaceFirst("_\\d+$", ""));
        return Pattern.compile("(?<![\\w$])\"?" + table + "(?:_\\d+)?\"?\\.");
    }

    /** Both sides of every {@code a = b} in the condition, however deep. */
    private static List<String> sidesOfEqualities(String condition) {
        List<String> sides = new ArrayList<>();
        SqlLexer lexer = new SqlLexer(condition, DatabaseProduct.POSTGRESQL);
        Deque<Integer> starts = new ArrayDeque<>(List.of(0));
        Deque<Integer> signs = new ArrayDeque<>(List.of(-1));
        int position = 0;
        while (position < condition.length()) {
            SqlLexer.Token token = lexer.tokenAt(position);
            if (token.end() == SqlLexer.UNREADABLE) {
                return sides;
            }
            char c = token.type() == TokenType.TEXT ? condition.charAt(position) : ' ';
            if (c == '(') {
                starts.push(position + 1);
                signs.push(-1);
            } else if (c == '=' && condition.startsWith(" = ", position - 1)) {
                signs.pop();
                signs.push(position);
            } else if (c == ')' && starts.size() > 1) {
                addSides(sides, condition, starts.pop(), signs.pop(), position);
            }
            position = token.end();
        }
        addSides(sides, condition, starts.pop(), signs.pop(), condition.length());
        return sides;
    }

    private static void addSides(List<String> sides, String condition, int start, int sign, int end) {
        if (sign >= 0) {
            sides.add(condition.substring(start, sign).strip());
            sides.add(condition.substring(sign + 1, end).strip());
        }
    }
}
