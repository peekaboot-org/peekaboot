package org.peekaboot.backend.tracing.query;

import java.util.SplittableRandom;
import java.util.function.IntPredicate;
import net.osslabz.jdbc.DatabaseProduct;
import org.peekaboot.backend.tracing.event.CapturedText;

/**
 * Statements for fuzzing {@link SqlLiteralMasker}. Two generators:
 *
 * <p>wild: hostile character soup, which the masker must read without throwing.
 *
 * <p>balanced: a statement built only from fragments that the product's own lexer reads as complete tokens (strings,
 * names, comments, dollar quotes, Tcl parameters, numbers, operators), joined by whitespace or by adjacencies the
 * lexer reads as two tokens. Every {@code 'secretNNN'} fragment therefore starts at a token boundary in the product's
 * reading and is a string literal there, as are the bodies and numbers that carry a marker, so no marker may appear in
 * the masked output. No other fragment can spell one. UNKNOWN is given statements built from a random known product's vocabulary.
 */
final class MaskerFuzzStatements {

    private static final String[] PIECES = {
        "'", "\"", "`", "$", "$a$", "$$", "$b$", "$€$", "$1", "\\", "*/", "/*", "--", "#", "//", "(", ")", "[", "]",
        "x", "a", "1", " ", "€", "é", "𝒳", "٣", "E", "q", "\n", "\r", ",", ":", "@", "?", " ", "!", "{", "}", "<", ">",
        "&", "U&", ";", "it's"
    };

    /** Planted in a number and, as {@link #STRING_MARKER}, inside the body of a string; neither may survive masking. */
    static final String NUMBER_MARKER = "7331337";

    static final String STRING_MARKER = "secret";

    /** Content that ends nothing, so more statements are read to the end instead of failing closed early. */
    private static final String[] MILD = {"x", "a", "1", " ", "€", "é", ",", "(", ")", "it", "-", "/", "*"};

    private static final String[] WILD_EXTRA = {
        "\uD835",
        "\uDCB3",
        "\u0000",
        " ",
        "　",
        "\f",
        "\u000B",
        "E'",
        "N'",
        "q'[",
        "Nq'{",
        "$tag$",
        "/*!",
        "--x",
        "-- ",
        "\r\n",
        "1e+",
        "1.",
        ".5",
        "0x",
        "$12.50",
        "$.99",
        ":a(",
        "@::a(",
        "'secret1'",
        " escape '\\'",
        " ESCAPE '\\\\'"
    };

    private static final DatabaseProduct[] KNOWN = {
        DatabaseProduct.POSTGRESQL, DatabaseProduct.MYSQL, DatabaseProduct.MARIADB, DatabaseProduct.ORACLE,
        DatabaseProduct.SQLSERVER, DatabaseProduct.H2, DatabaseProduct.HSQLDB, DatabaseProduct.DERBY,
        DatabaseProduct.SQLITE
    };

    private final SplittableRandom random;
    private int secrets;

    /** MySQL and MariaDB read a backslash in every string as an escape, PostgreSQL on request in all but a few. */
    private boolean backslashEscapes;

    private boolean doubleQuotedStrings;

    MaskerFuzzStatements(SplittableRandom random) {
        this.random = random;
    }

    String wild() {
        StringBuilder sql = new StringBuilder();
        if (random.nextInt(4) == 0) {
            sql.append("SELECT ");
        }
        int pieces = random.nextInt(1, 40);
        for (int i = 0; i < pieces; i++) {
            int kind = random.nextInt(10);
            if (kind < 6) {
                sql.append(PIECES[random.nextInt(PIECES.length)]);
            } else if (kind < 8) {
                sql.append(WILD_EXTRA[random.nextInt(WILD_EXTRA.length)]);
            } else {
                sql.append((char) random.nextInt(0, 0x10000));
            }
        }
        if (random.nextInt(2000) == 0) {
            // around the cap, to reach the cut path
            int target = CapturedText.MAX_LENGTH + random.nextInt(-3, 4);
            while (sql.length() < target) {
                sql.append(PIECES[random.nextInt(PIECES.length)]);
            }
        }
        return sql.toString();
    }

    String balanced(DatabaseProduct product) {
        secrets = 0;
        if (product == DatabaseProduct.UNKNOWN) {
            product = KNOWN[random.nextInt(KNOWN.length)];
        }
        doubleQuotedStrings = product == DatabaseProduct.MYSQL || product == DatabaseProduct.MARIADB;
        backslashEscapes = doubleQuotedStrings;
        return statement(product);
    }

    /** As {@link #balanced} for PostgreSQL with {@code standard_conforming_strings} off. */
    String balancedForEscapingPostgresql() {
        secrets = 0;
        doubleQuotedStrings = false;
        backslashEscapes = true;
        return statement(DatabaseProduct.POSTGRESQL);
    }

    private String statement(DatabaseProduct product) {
        StringBuilder sql = new StringBuilder("SELECT ");
        int fragments = random.nextInt(2, 22);
        for (int i = 0; i < fragments; i++) {
            if (i > 0) {
                sql.append(separator());
            }
            fragment(product, sql);
        }
        return sql.toString();
    }

    private String separator() {
        return switch (random.nextInt(8)) {
            case 0 -> "\t";
            case 1 -> "\n";
            case 2 -> "\r\n";
            case 3 -> "\r";
            default -> " ";
        };
    }

    private void secret(StringBuilder sql) {
        sql.append("'secret").append(secrets).append('\'');
        secrets++;
    }

    private void fragment(DatabaseProduct product, StringBuilder sql) {
        if (random.nextInt(5) == 0) {
            secret(sql);
            return;
        }
        if (random.nextInt(12) == 0) {
            escapeClause(sql);
            return;
        }
        switch (product) {
            case POSTGRESQL -> postgresql(sql);
            case MYSQL, MARIADB -> mysql(sql);
            case SQLITE -> sqlite(sql);
            case SQLSERVER -> sqlServer(sql);
            case ORACLE -> oracle(sql);
            case H2 -> h2(sql);
            case HSQLDB -> hsqldb(sql);
            default -> common(sql, false);
        }
    }

    /** The backslash of a LIKE as the product spells it, or a longer literal that starts with it. */
    private void escapeClause(StringBuilder sql) {
        sql.append(pick("escape", "ESCAPE", "Escape")).append(pick(" ", "\n", " \t"));
        String backslash = backslashEscapes ? "\\\\" : "\\";
        sql.append('\'');
        if (random.nextInt(3) > 0) {
            sql.append(backslash);
        } else if (backslashEscapes && random.nextBoolean()) {
            sql.append("\\' ").append(STRING_MARKER);
        } else {
            sql.append(backslash).append(pick("''", "a", "'' ")).append(STRING_MARKER);
        }
        sql.append('\'');
    }

    /** Standard SQL every product reads the same way. */
    private void common(StringBuilder sql, boolean carriageReturnEndsALine) {
        switch (random.nextInt(7)) {
            case 0 -> sql.append(asciiName());
            case 1 -> sql.append(decimal());
            case 2 -> standardString(sql);
            case 3 -> {
                if (doubleQuotedStrings) {
                    backslashString(sql, '"');
                } else {
                    quotedName(sql, '"', '"');
                }
            }
            case 4 -> lineComment(sql, true, carriageReturnEndsALine, false);
            case 5 -> blockComment(sql, false);
            default -> sql.append(pick(",", "=", "(", ")", "+", "*", "<", ">", ";", ".", "?", "-", "/", "%"));
        }
    }

    private void postgresql(StringBuilder sql) {
        switch (random.nextInt(16)) {
            case 0 -> sql.append(postgresName());
            case 1 -> {
                // PostgreSQL 14 reads 1a$b$ as the number 1 and the name a$b$
                sql.append(decimal());
                if (random.nextBoolean()) {
                    // no e, x, b, o or _ first, which newer versions read on as part of the number
                    sql.append(pick("a", "c", "€", "é", "𝒳", "٣", "\u00A0")).append(postgresName());
                }
            }
            case 2 -> {
                sql.append('$').append(random.nextInt(1, 20));
                if (random.nextBoolean()) {
                    sql.append(postgresName());
                }
            }
            case 3 -> escapeString(sql, pick("E", "e"));
            case 4 -> dollarQuote(sql);
            case 5 -> {
                // a dollar quote opens right after a plain number
                sql.append(random.nextBoolean() ? decimal() : random.nextInt(10) + ".");
                dollarQuote(sql);
            }
            case 6 -> {
                // a name that is no string prefix, then a standard string
                String name = postgresName();
                if (name.matches("(?i)[enxbu]")) {
                    name = "€" + name;
                }
                sql.append(name);
                standardString(sql);
            }
            case 7 -> {
                // PostgreSQL 14 reads 1E'..' as 1 and an escape string
                sql.append(random.nextInt(10));
                escapeString(sql, "E");
            }
            case 8 -> {
                // a token that ends at its closing character, then a dollar quote or string
                closedToken(sql);
                if (random.nextBoolean()) {
                    dollarQuote(sql);
                } else {
                    escapeString(sql, "E");
                }
            }
            // a backslash never escapes in the others
            case 9 -> prefixedString(sql, backslashEscapes ? pick("N", "n") : pick("N", "X", "B", "n", "x", "b"));
            case 10 -> lineComment(sql, true, true, false);
            case 11 -> blockComment(sql, true);
            case 12 -> quotedName(sql, '"', '"');
            case 13 -> {
                // refused where a backslash escapes
                sql.append(backslashEscapes ? "" : "U&");
                standardString(sql);
            }
            case 14 -> sql.append(pick("::", "#", "@", "||", "[1]", "~", "!=", "^", "&", "|"));
            default -> common(sql, true);
        }
    }

    private void closedToken(StringBuilder sql) {
        switch (random.nextInt(4)) {
            case 0 -> standardString(sql);
            case 1 -> quotedName(sql, '"', '"');
            case 2 -> dollarQuote(sql);
            default -> sql.append(pick(")", "]", "(", ",", "="));
        }
    }

    private void mysql(StringBuilder sql) {
        switch (random.nextInt(12)) {
            case 0 -> sql.append(mysqlName());
            case 1 -> backslashString(sql, '\'');
            case 2 -> backslashString(sql, '"');
            case 3 -> quotedName(sql, '`', '`');
            case 4 -> lineComment(sql, true, false, true);
            case 5 -> {
                sql.append('#').append(content(c -> c != '\n'));
                sql.append(random.nextBoolean() ? "\n" : "\r\n");
            }
            case 6 -> blockComment(sql, false);
            case 7 -> {
                // MySQL reads a--'x' as a minus a negated string
                sql.append(mysqlName()).append("--");
                backslashString(sql, '\'');
            }
            case 8 -> sql.append(pick("@a", "@@global.x", "@`x`", "/*!50000 1 */", "1e5", ":=", "&&", "<=>"));
            case 9 -> {
                sql.append('@');
                backslashString(sql, '\'');
            }
            case 10 -> prefixedString(sql, pick("N", "_utf8mb4"));
            default -> common(sql, false);
        }
    }

    private void sqlite(StringBuilder sql) {
        switch (random.nextInt(11)) {
            case 0 -> sql.append(sqliteName());
            case 1, 2 -> {
                // SQLite's Tcl parameter: a sigil, name characters with :: glue, then (...) up to a space or )
                sql.append(pick("$", ":", "@", "#"));
                if (random.nextInt(4) == 0) {
                    sql.append("::");
                }
                sql.append(sqliteName());
                if (random.nextInt(4) == 0) {
                    sql.append("::").append(sqliteName());
                }
                if (random.nextInt(3) > 0) {
                    sql.append('(')
                            .append(content(c -> !Character.isWhitespace(c) && c != ')' && c != ' '))
                            .append(')');
                }
            }
            case 3 -> sql.append(pick("?", "?1", "?12", ":a", "@a", "$a", "$1"));
            case 4 -> quotedName(sql, '`', '`');
            case 5 -> sql.append('[').append(content(c -> c != ']')).append(']');
            case 6 -> lineComment(sql, true, false, true);
            case 7 -> prefixedString(sql, pick("X", "x"));
            default -> common(sql, false);
        }
    }

    private void sqlServer(StringBuilder sql) {
        switch (random.nextInt(8)) {
            case 0 -> quotedName(sql, '[', ']');
            case 1 -> prefixedString(sql, "N");
            case 2 -> blockComment(sql, true);
            case 3 -> sql.append(pick("@a", "@@rowcount", "#temp", "##g", "$12.50", "$.99", "a$b", "a@b"));
            default -> common(sql, false);
        }
    }

    private void oracle(StringBuilder sql) {
        switch (random.nextInt(7)) {
            case 0 -> {
                String[] pair = pick(new String[][] {{"[", "]"}, {"{", "}"}, {"(", ")"}, {"<", ">"}, {"!", "!"}});
                String close = pair[1] + "'";
                String body;
                do {
                    body = literalContent(c -> true);
                } while ((body + close).indexOf(close) != body.length());
                sql.append(pick("q'", "Q'", "nq'", "Nq'"))
                        .append(pair[0])
                        .append(body)
                        .append(close);
            }
            case 1 -> prefixedString(sql, "N");
            case 2 -> sql.append(pick(":a", ":1", "a$b", "a#b"));
            default -> common(sql, false);
        }
    }

    private void h2(StringBuilder sql) {
        switch (random.nextInt(8)) {
            case 0 -> {
                String body;
                do {
                    body = literalContent(c -> true);
                } while (("$$" + body + "$$").indexOf("$$", 2) != body.length() + 2);
                if (random.nextBoolean()) {
                    sql.append(random.nextInt(10));
                }
                sql.append("$$").append(body).append("$$");
            }
            case 1 ->
                sql.append("//").append(content(c -> c != '\n' && c != '\r')).append('\n');
            case 2 -> blockComment(sql, true);
            case 3 -> lineComment(sql, false, true, false);
            case 4 -> prefixedString(sql, pick("X", "N"));
            default -> common(sql, true);
        }
    }

    private void hsqldb(StringBuilder sql) {
        if (random.nextInt(4) == 0) {
            lineComment(sql, false, true, false);
        } else {
            common(sql, true);
        }
    }

    private String asciiName() {
        StringBuilder name = new StringBuilder().append(pick("a", "b", "t", "E", "N", "X", "B", "U", "Q", "_", "col"));
        int length = random.nextInt(4);
        for (int i = 0; i < length; i++) {
            name.append(pick("a", "1", "0", "_", "x", "E"));
        }
        return name.toString();
    }

    /** PostgreSQL's ident_start then ident_cont: ASCII letters, digits, _, $ and every non-ASCII character. */
    private String postgresName() {
        StringBuilder name =
                new StringBuilder().append(pick("a", "b", "E", "N", "X", "U", "B", "_", "€", "é", "𝒳", "٣", " "));
        int length = random.nextInt(5);
        for (int i = 0; i < length; i++) {
            name.append(pick("a", "1", "0", "_", "$", "€", "é", "𝒳", "٣", "E", "x", "e"));
        }
        return name.toString();
    }

    /** SQLite's IdChar run, started by a letter, _ or a non-ASCII character. */
    private String sqliteName() {
        StringBuilder name = new StringBuilder().append(pick("a", "b", "_", "€", "é", "𝒳", "x"));
        int length = random.nextInt(4);
        for (int i = 0; i < length; i++) {
            name.append(pick("a", "1", "_", "$", "€", "é", "𝒳"));
        }
        return name.toString();
    }

    /** MySQL names start with a letter here, to stay clear of its number and exponent rules. */
    private String mysqlName() {
        StringBuilder name = new StringBuilder().append(pick("a", "b", "t", "_", "$a", "col"));
        int length = random.nextInt(4);
        for (int i = 0; i < length; i++) {
            name.append(pick("a", "1", "_", "$", "é", "€"));
        }
        return name.toString();
    }

    private String decimal() {
        StringBuilder number =
                new StringBuilder().append(random.nextInt(4) == 0 ? NUMBER_MARKER : random.nextInt(0, 1000));
        if (random.nextBoolean()) {
            number.append('.').append(random.nextInt(0, 100));
        }
        if (random.nextInt(4) == 0) {
            number.append(pick("e", "E")).append(pick("", "+", "-")).append(random.nextInt(1, 20));
        }
        return number.toString();
    }

    /** Standard SQL string: a doubled quote stays inside, a backslash is a plain character. */
    private void standardString(StringBuilder sql) {
        if (backslashEscapes) {
            backslashString(sql, '\'');
            return;
        }
        sql.append('\'').append(literalContent(c -> true).replace("'", "''")).append('\'');
    }

    private void prefixedString(StringBuilder sql, String prefix) {
        sql.append(prefix);
        standardString(sql);
    }

    /** PostgreSQL's E'' and MySQL's strings: backslash escapes the next character. */
    private void escapeString(StringBuilder sql, String prefix) {
        sql.append(prefix);
        backslashString(sql, '\'');
    }

    private void backslashString(StringBuilder sql, char quote) {
        sql.append(quote);
        for (char c : literalContent(ch -> true).toCharArray()) {
            if (c == '\\') {
                sql.append("\\\\");
            } else if (c == quote) {
                sql.append(random.nextBoolean() ? "\\" + quote : "" + quote + quote);
            } else {
                sql.append(c);
            }
        }
        sql.append(quote);
    }

    private void quotedName(StringBuilder sql, char open, char close) {
        String body = content(c -> true);
        sql.append(open)
                .append(body.replace(String.valueOf(close), "" + close + close))
                .append(close);
    }

    private void lineComment(
            StringBuilder sql, boolean dashDash, boolean carriageReturnEndsALine, boolean carriageReturnInside) {
        sql.append("--");
        // MySQL needs a space after --; every other product takes it either way
        sql.append(dashDash ? " " : pick("", " ", "-", "x"));
        sql.append(content(c -> c != '\n' && (carriageReturnInside || c != '\r')));
        sql.append(carriageReturnEndsALine ? pick("\n", "\r\n", "\r") : pick("\n", "\r\n"));
    }

    private void blockComment(StringBuilder sql, boolean nest) {
        String comment;
        do {
            comment = "/*" + content(c -> true) + "*/";
        } while (comment.indexOf("/*", 1) >= 0
                || comment.indexOf("*/") != comment.length() - 2
                || comment.startsWith("/*!")
                || comment.startsWith("/*+"));
        if (nest && random.nextBoolean()) {
            String inner;
            do {
                inner = "/*" + content(c -> true) + "*/";
            } while (inner.indexOf("/*", 1) >= 0 || inner.indexOf("*/") != inner.length() - 2);
            comment = comment.substring(0, 2) + " " + inner + " " + comment.substring(2);
        }
        sql.append(comment);
    }

    private void dollarQuote(StringBuilder sql) {
        String delimiter = "$" + pick("", "a", "b", "€", "tag", "é1") + "$";
        String quoted;
        do {
            quoted = delimiter + literalContent(c -> true) + delimiter;
        } while (quoted.indexOf(delimiter, delimiter.length()) != quoted.length() - delimiter.length());
        sql.append(quoted);
    }

    /** Text for inside a quote or comment; it never spells a marker, and the predicate drops what would end the token. */
    private String content(IntPredicate keep) {
        StringBuilder text = new StringBuilder();
        int pieces = random.nextInt(0, 6);
        for (int i = 0; i < pieces; i++) {
            String piece =
                    random.nextBoolean() ? MILD[random.nextInt(MILD.length)] : PIECES[random.nextInt(PIECES.length)];
            if (piece.chars().allMatch(keep)) {
                text.append(piece);
            }
        }
        return text.toString();
    }

    /** Content for the body of a string the product reads as a literal, with a marker that must not survive masking. */
    private String literalContent(IntPredicate keep) {
        String text = content(keep);
        int at = random.nextInt(text.length() + 1);
        return text.substring(0, at) + STRING_MARKER + text.substring(at);
    }

    private String pick(String... options) {
        return options[random.nextInt(options.length)];
    }

    private <T> T pick(T[] options) {
        return options[random.nextInt(options.length)];
    }

    /** The number of {@code 'secretNNN'} literals in the last balanced statement. */
    int secrets() {
        return secrets;
    }

    private static boolean isControl(int cp) {
        return cp < 0x20 || cp == 0x7F || (cp >= 0x80 && cp < 0xA1);
    }

    static String escape(String text) {
        StringBuilder escaped = new StringBuilder();
        text.codePoints().forEach(cp -> {
            if (isControl(cp) || Character.getType(cp) == Character.SURROGATE) {
                escaped.append(String.format("\\u%04X", cp));
            } else {
                escaped.appendCodePoint(cp);
            }
        });
        return escaped.toString();
    }
}
