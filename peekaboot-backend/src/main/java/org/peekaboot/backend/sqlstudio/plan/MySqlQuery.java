package org.peekaboot.backend.sqlstudio.plan;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.osslabz.jdbc.DatabaseProduct;
import org.peekaboot.backend.text.SqlLexer;
import org.peekaboot.backend.text.SqlLexer.Token;

/** The statement as MySQL writes it into its plan, with a number in front of each select. */
final class MySqlQuery {

    private static final String NUMBER_START = "/* select#";
    private static final String NUMBER_END = " */";

    /** A select after one of these gives rows, and the plan has its steps without its number. */
    private static final Set<String> BEFORE_A_TABLE =
            Set.of("from", "join", "lateral", "as", "union", "all", "distinct", "except", "intersect");

    private static final Set<String> BEFORE_A_COLUMN = Set.of("select", ",");

    /** These may leave a value out that a row does not need. */
    private static final Pattern SKIPS = Pattern.compile("\\b(?:if|ifnull|coalesce)\\(|\\bcase\\b");

    private final String query;

    /** The word or sign before each select but the first, by how a step refers to the select. */
    private final Map<String, String> before = new HashMap<>();

    private final Set<String> numbers = new HashSet<>();

    MySqlQuery(String query) {
        this.query = query.toLowerCase(Locale.ROOT);
        int start = this.query.indexOf(NUMBER_START);
        while (start >= 0) {
            int end = this.query.indexOf(NUMBER_END, start);
            if (end < 0) {
                break;
            }
            String number = this.query.substring(start + NUMBER_START.length(), end);
            numbers.add(number);
            if (!"1".equals(number)) {
                before.putIfAbsent("(select #" + number + ")", wordBefore(start));
            }
            start = this.query.indexOf(NUMBER_START, end);
        }
    }

    /** The subqueries that give a value, as steps refer to them. */
    Stream<String> values() {
        return before.entrySet().stream()
                .filter(select -> !BEFORE_A_TABLE.contains(select.getValue()))
                .map(Map.Entry::getKey);
    }

    /**
     * Whether it has all selects of {@code sql}, the statement as it was written. MySQL runs a derived table of one row
     * while it plans, and then has only its values here and nothing of it in the plan. It also leaves out a select it
     * merged into another, which looks the same.
     */
    boolean hasAllSelectsOf(String sql) {
        SqlLexer lexer = new SqlLexer(sql, DatabaseProduct.MYSQL);
        int selects = 0;
        int position = 0;
        while (position < sql.length()) {
            Token token = lexer.tokenAt(position);
            if (token.end() == SqlLexer.UNREADABLE) {
                return false;
            }
            if ("select".equalsIgnoreCase(sql.substring(position, token.end()))) {
                selects++;
            }
            position = token.end();
        }
        return selects <= numbers.size();
    }

    /** How many common table expressions MySQL kept, instead of merging them into the select that uses them. */
    long tableExpressions() {
        return before.values().stream().filter("as"::equals).count();
    }

    /** Whether the subquery is a column of its own, computed for every row. */
    boolean isAColumn(String mention) {
        return BEFORE_A_COLUMN.contains(before.getOrDefault(mention, "")) && !mayBeSkippedIn(query);
    }

    /** Whether something in {@code expression} can keep MySQL from computing the rest of it. */
    static boolean mayBeSkippedIn(String expression) {
        return SKIPS.matcher(expression).find();
    }

    private String wordBefore(int position) {
        int end = position;
        while (end > 0 && (query.charAt(end - 1) == ' ' || query.charAt(end - 1) == '(')) {
            end--;
        }
        int start = end;
        while (start > 0 && Character.isLetter(query.charAt(start - 1))) {
            start--;
        }
        return start == end && end > 0 ? query.substring(end - 1, end) : query.substring(start, end);
    }
}
