package org.peekaboot.backend.sqlstudio.plan;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * One condition as MySQL writes it into a plan: the tables it names, and whether it holds a column to a constant. Which
 * constant does not matter, because MySQL writes the same one as {@code DATE'...'} here and {@code TIMESTAMP'...'} there.
 */
final class MySqlCondition {

    private final String text;
    private final Set<String> tables;
    private final boolean columnsAreBare;
    private final Set<String> named = new HashSet<>();
    private boolean holdsToAConstant;

    /** What stands between one pair of parentheses. MySQL puts each comparison between its own. */
    private static final class Level {

        private boolean namesATable;
        private boolean operandNamesATable;
        private boolean leftNamesATable;
        private boolean isEquality;
    }

    private MySqlCondition(String text, Set<String> tables, boolean columnsAreBare) {
        this.text = text;
        this.tables = tables;
        this.columnsAreBare = columnsAreBare;
        read();
    }

    /** {@code tables}: what the plan calls its tables; other names before a dot are none. */
    static MySqlCondition of(String text, Set<String> tables) {
        return new MySqlCondition(text, tables, false);
    }

    /** A condition on an index, which writes the columns of its own table without the table. */
    static MySqlCondition onAnIndex(String text, Set<String> tables) {
        return new MySqlCondition(text, tables, true);
    }

    Set<String> named() {
        return named;
    }

    /** Whether it says that something is equal to a value that comes from no table. */
    boolean holdsToAConstant() {
        return holdsToAConstant;
    }

    private void read() {
        Deque<Level> levels = new ArrayDeque<>();
        levels.push(new Level());
        int position = 0;
        while (position < text.length()) {
            char c = text.charAt(position);
            int end = position + 1;
            if (c == '\'') {
                end = endOfQuoted(position);
            } else if (c == '`') {
                end = endOfQuoted(position);
                readName(text.substring(position + 1, Math.max(position + 1, end - 1)), end, levels.element());
            } else if (Character.isJavaIdentifierStart(c)) {
                end = endOfWord(position);
                readName(text.substring(position, end), end, levels.element());
            } else {
                readSign(position, levels);
            }
            position = end;
        }
        levels.forEach(this::endComparison);
    }

    private void readName(String name, int end, Level level) {
        String table = name.replace("``", "`");
        if (text.startsWith(".", end) && tables.contains(table)) {
            named.add(table);
            level.operandNamesATable = true;
        }
    }

    private void readSign(int position, Deque<Level> levels) {
        Level level = levels.element();
        switch (text.charAt(position)) {
            case '(' -> levels.push(new Level());
            case ')' -> {
                endComparison(level);
                if (levels.size() > 1) {
                    levels.pop();
                    levels.element().operandNamesATable |= level.namesATable;
                }
            }
            case ',' -> endComparison(level);
            case '=' -> {
                if (isEquality(position)) {
                    level.isEquality = true;
                    level.leftNamesATable = level.operandNamesATable;
                    level.namesATable |= level.operandNamesATable;
                    level.operandNamesATable = false;
                }
            }
            default -> {
                // no other sign ends an operand of an equality
            }
        }
    }

    /** {@code =} and {@code <=>}, but not {@code <=}, {@code >=} and {@code !=}. */
    private boolean isEquality(int sign) {
        char before = sign == 0 ? ' ' : text.charAt(sign - 1);
        return before == '<' ? text.startsWith(">", sign + 1) : before != '>' && before != '!';
    }

    private void endComparison(Level level) {
        if (level.isEquality) {
            boolean bothNameATable = level.leftNamesATable && level.operandNamesATable;
            boolean oneNamesATable = level.leftNamesATable || level.operandNamesATable;
            holdsToAConstant |= columnsAreBare ? !oneNamesATable : !bothNameATable;
        }
        level.namesATable |= level.operandNamesATable;
        level.operandNamesATable = false;
        level.isEquality = false;
    }

    /** A doubled quote is part of the text or the name. */
    private int endOfQuoted(int start) {
        char quote = text.charAt(start);
        int position = start + 1;
        while (position < text.length()) {
            char c = text.charAt(position);
            if (c == quote && !text.startsWith(String.valueOf(quote), position + 1)) {
                return position + 1;
            }
            position += (c == '\\' && quote == '\'') || c == quote ? 2 : 1;
        }
        return text.length();
    }

    private int endOfWord(int start) {
        int end = start + 1;
        while (end < text.length() && Character.isJavaIdentifierPart(text.charAt(end))) {
            end++;
        }
        return end;
    }
}
