package org.peekaboot.backend.tracing.query;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.osslabz.jdbc.DatabaseProduct;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.tracing.event.CapturedText;

/**
 * A statement with every literal replaced by {@code ?}: single-quoted strings with their prefix, dollar-quoted
 * strings, numbers with the rest of their word, SQL Server money, and double-quoted tokens unless the product is
 * known to read them as names. Identifiers, keywords, placeholders and comments stay as written.
 *
 * <p>Fails closed: from the first point where the dialects disagree or the text cannot be read (an unterminated
 * quote, identifier or block comment, Oracle's {@code q'} quoting, a backslash inside any literal but PostgreSQL's
 * {@code E''} string, MySQL's {@code #}, {@code /*!} and MariaDB's {@code /*M!}, H2's {@code //}, a {@code $} that is no money outside
 * PostgreSQL or right after a name character on it, a {@code $}, {@code :} or {@code @} before a name character where
 * SQLite may read a parameter, a nested block comment outside PostgreSQL and SQL Server, {@code --} before anything
 * but an ASCII space or control character where MySQL may read it, a lone carriage return in a {@code --} comment
 * where it may not end the line, a {@code [} outside SQL Server, a backtick outside MySQL, MariaDB and SQLite, three quote characters in a row
 * where the product is unknown), everything to the end becomes one {@code ?}. So
 * does the text of a statement longer than {@link CapturedText#MAX_LENGTH}, cut to fit it.
 * {@code SqlNormalizer} is not reused because it keeps an unterminated literal as written.
 */
final class SqlLiteralMasker {

    private static final String PLACEHOLDER = "?";

    /** Marks a token that runs to the end of the text unterminated, or that no dialect-independent reading covers. */
    private static final int UNREADABLE = -1;

    private static final Set<String> STRING_PREFIXES = Set.of("E", "N", "X", "B");

    private static final Set<String> ORACLE_QUOTE_PREFIXES = Set.of("Q", "NQ");

    /** PostgreSQL's lexer takes every non-ASCII character into a tag. */
    private static final Pattern DOLLAR_QUOTE_DELIMITER =
            Pattern.compile("\\$(?:[A-Za-z_\\x{80}-\\x{10FFFF}][A-Za-z0-9_\\x{80}-\\x{10FFFF}]*)?\\$");

    /** MySQL and MariaDB read {@code "x"} as a string; SQLite reads it as one when it names no column. */
    private static final Set<DatabaseProduct> DOUBLE_QUOTED_NAMES = EnumSet.of(
            DatabaseProduct.POSTGRESQL,
            DatabaseProduct.ORACLE,
            DatabaseProduct.SQLSERVER,
            DatabaseProduct.H2,
            DatabaseProduct.HSQLDB,
            DatabaseProduct.DERBY);

    /** Only these read a backtick as a name quote; elsewhere it reads two ways. */
    private static final Set<DatabaseProduct> BACKTICK_NAMES =
            EnumSet.of(DatabaseProduct.MYSQL, DatabaseProduct.MARIADB, DatabaseProduct.SQLITE);

    private static final Set<DatabaseProduct> NESTED_COMMENTS =
            EnumSet.of(DatabaseProduct.POSTGRESQL, DatabaseProduct.SQLSERVER);

    /** MySQL and SQLite run a line comment on to the next line feed. */
    private static final Set<DatabaseProduct> CARRIAGE_RETURN_ENDS_A_LINE =
            EnumSet.of(DatabaseProduct.POSTGRESQL, DatabaseProduct.H2, DatabaseProduct.HSQLDB);

    /** SQLite's Tcl-style parameters, which run on over quotes; an unknown product may be SQLite. */
    private static final Set<DatabaseProduct> TCL_PARAMETERS =
            EnumSet.of(DatabaseProduct.SQLITE, DatabaseProduct.UNKNOWN);

    /** MySQL and MariaDB read {@code --} as a comment only before an ASCII space or control character. */
    private static final Set<DatabaseProduct> DASH_DASH_NEEDS_A_SPACE =
            EnumSet.of(DatabaseProduct.MYSQL, DatabaseProduct.MARIADB, DatabaseProduct.UNKNOWN);

    private final String sql;
    private final boolean doubleQuotesAreLiterals;
    private final boolean backticksAreNames;
    private final boolean bracketsAreNames;
    private final boolean tripleQuotesAreUnreadable;
    private final boolean escapeStrings;
    private final boolean dollarQuotes;
    private final boolean tclParameters;
    private final boolean commentsNest;
    private final boolean dashDashNeedsASpace;
    private final boolean carriageReturnEndsALine;

    private SqlLiteralMasker(String sql, DatabaseProduct product) {
        this.sql = sql;
        this.doubleQuotesAreLiterals = !DOUBLE_QUOTED_NAMES.contains(product);
        this.backticksAreNames = BACKTICK_NAMES.contains(product);
        this.bracketsAreNames = product == DatabaseProduct.SQLSERVER;
        this.tripleQuotesAreUnreadable = product == DatabaseProduct.UNKNOWN;
        this.escapeStrings = product == DatabaseProduct.POSTGRESQL;
        this.dollarQuotes = product == DatabaseProduct.POSTGRESQL;
        this.tclParameters = TCL_PARAMETERS.contains(product);
        this.commentsNest = NESTED_COMMENTS.contains(product);
        this.dashDashNeedsASpace = DASH_DASH_NEEDS_A_SPACE.contains(product);
        this.carriageReturnEndsALine = CARRIAGE_RETURN_ENDS_A_LINE.contains(product);
    }

    /** {@code product} as the query's JDBC URL names it; an unknown one reads {@code "x"} as a string. */
    static MaskedSql mask(String sql, DatabaseProduct product) {
        if (sql.length() <= CapturedText.MAX_LENGTH) {
            return new SqlLiteralMasker(sql, product).masked();
        }
        // the placeholder that ends the head keeps the result within the cap Peekaboot stores
        String head = CapturedText.head(sql, CapturedText.MAX_LENGTH - PLACEHOLDER.length());
        MaskedSql masked = new SqlLiteralMasker(head, product).masked();
        return masked.maskedToTheEnd() ? masked : new MaskedSql(masked.text() + PLACEHOLDER, true);
    }

    /**
     * The first word after whitespace, comments and a JDBC escape's opening brace, upper-cased; null when the statement opens with anything else.
     * {@code product} decides whether block comments nest.
     */
    static @Nullable String firstKeyword(String sql, DatabaseProduct product) {
        SqlLiteralMasker scanner = new SqlLiteralMasker(sql, product);
        int position = 0;
        while (position < sql.length()) {
            char c = sql.charAt(position);
            if (Character.isWhitespace(c) || c == '{') {
                position++;
            } else if (sql.startsWith("--", position)) {
                position = scanner.endOfLineComment(position);
                if (position == UNREADABLE) {
                    return null;
                }
            } else if (sql.startsWith("/*", position)) {
                position = scanner.endOfBlockComment(position);
                if (position == UNREADABLE) {
                    return null;
                }
            } else if (isWordStart(c)) {
                return sql.substring(position, scanner.endOfWord(position)).toUpperCase(Locale.ROOT);
            } else {
                return null;
            }
        }
        return null;
    }

    private MaskedSql masked() {
        StringBuilder masked = new StringBuilder(sql.length());
        int position = 0;
        while (position < sql.length()) {
            Token token = tokenAt(position);
            if (token.end() == UNREADABLE) {
                return new MaskedSql(masked.append(PLACEHOLDER).toString(), true);
            }
            masked.append(token.literal() ? PLACEHOLDER : sql.substring(position, token.end()));
            position = token.end();
        }
        return new MaskedSql(masked.toString(), false);
    }

    private Token tokenAt(int start) {
        return switch (sql.charAt(start)) {
            case '-', '/', '#' -> commentAt(start);
            case '\'', '"', '`', '[' -> quotedAt(start);
            case '$' -> dollarQuotedAt(start);
            case ':', '@' -> Token.copied(opensATclParameter(start) ? UNREADABLE : start + 1);
            default -> wordOrNumberAt(start);
        };
    }

    /** A comment opening at {@code start}, else the single character there. */
    private Token commentAt(int start) {
        if (sql.startsWith("--", start)) {
            boolean comment = !dashDashNeedsASpace || start + 2 == sql.length() || sql.charAt(start + 2) <= ' ';
            // MySQL needs an ASCII space or control character after --, a--'x' there subtracts a string
            return Token.copied(comment ? endOfLineComment(start) : UNREADABLE);
        }
        if (sql.startsWith("/*!", start)
                || sql.startsWith("/*M!", start)
                || sql.charAt(start) == '#'
                || sql.startsWith("//", start)) {
            // MySQL and MariaDB run the body of /*! and /*M!, MySQL reads # as a comment, H2 reads // as one, where
            // others read them otherwise
            return Token.copied(UNREADABLE);
        }
        if (sql.startsWith("/*", start)) {
            return Token.copied(endOfBlockComment(start));
        }
        return Token.copied(start + 1);
    }

    private Token quotedAt(int start) {
        char quote = sql.charAt(start);
        if (quote == '[') {
            // a name in SQL Server, an array subscript in PostgreSQL, so a quote inside reads two ways
            return Token.copied(bracketsAreNames ? endOfIdentifier(start, ']') : UNREADABLE);
        }
        if (quote == '`') {
            // a name quote in MySQL, MariaDB and SQLite, otherwise a quote inside reads two ways
            return Token.copied(backticksAreNames ? endOfIdentifier(start, quote) : UNREADABLE);
        }
        if (tripleQuotesAreUnreadable && sql.startsWith(String.valueOf(quote).repeat(3), start)) {
            // an unknown product may read '''a'x''' as doubled quotes or as an empty string and more strings
            return Token.masked(UNREADABLE);
        }
        return quote == '"' && !doubleQuotesAreLiterals
                ? Token.copied(endOfIdentifier(start, quote))
                : Token.masked(endOfLiteral(start, quote, false));
    }

    /** A dollar-quoted string or SQL Server money ({@code $12.50}, {@code $.99}) opening at {@code start}, else the {@code $}. */
    private Token dollarQuotedAt(int start) {
        if (dollarQuotes && start > 0 && isNameCharacter(sql.charAt(start - 1))) {
            // PostgreSQL reads a€$b$ and €1$a$ on as a name, and before 15 1a$b$ as 1 and the name a$b$
            return Token.copied(UNREADABLE);
        }
        if (opensATclParameter(start)) {
            return Token.copied(UNREADABLE);
        }
        if (isDigitAt(start + 1) || (sql.startsWith(".", start + 1) && isDigitAt(start + 2))) {
            // a PostgreSQL $1 masks to the ? a JDBC placeholder already is
            return Token.masked(endOfNumber(start + 1));
        }
        if (!dollarQuotes) {
            // MySQL reads $$ as a name, SQLite $a$ as a parameter, so reading a dollar quote would end a literal early
            return Token.copied(UNREADABLE);
        }
        Matcher delimiter = DOLLAR_QUOTE_DELIMITER.matcher(sql).region(start, sql.length());
        return delimiter.lookingAt()
                ? Token.masked(endOfDollarQuoted(delimiter.group(), delimiter.end()))
                : Token.copied(start + 1);
    }

    /** SQLite reads {@code $1(it's)} as one parameter: a sigil, name characters, then anything up to a space or ). */
    private boolean opensATclParameter(int sigil) {
        return tclParameters && sigil + 1 < sql.length() && isNameCharacter(sql.charAt(sigil + 1));
    }

    private Token wordOrNumberAt(int start) {
        if (isWordStart(sql.charAt(start))) {
            return wordAt(start);
        }
        return startsANumber(start) ? Token.masked(endOfNumber(start)) : Token.copied(start + 1);
    }

    /** A whole word, so a prefix is never the tail of an identifier such as {@code seq'x'}. */
    private Token wordAt(int start) {
        int end = endOfWord(start);
        String word = sql.substring(start, end).toUpperCase(Locale.ROOT);
        if (sql.startsWith("'", end)) {
            if (STRING_PREFIXES.contains(word)) {
                // PostgreSQL reads €E'a\' as the name €E and a standard string
                boolean escapeString = escapeStrings && "E".equals(word) && !followsNonAscii(start);
                return Token.masked(endOfLiteral(end, '\'', escapeString));
            }
            if (ORACLE_QUOTE_PREFIXES.contains(word)) {
                return Token.masked(UNREADABLE);
            }
        }
        if ("U".equals(word) && sql.startsWith("&'", end)) {
            return Token.masked(endOfLiteral(end + 1, '\'', false));
        }
        return Token.copied(end);
    }

    private int endOfLiteral(int openingQuote, char quote, boolean backslashEscapes) {
        int position = openingQuote + 1;
        while (position < sql.length()) {
            char c = sql.charAt(position);
            if (c == '\\') {
                if (!backslashEscapes) {
                    // MySQL reads \' as an escaped quote and standard SQL as the end, so neither reading is safe
                    return UNREADABLE;
                }
                position += 2;
            } else if (c != quote) {
                position++;
            } else if (position + 1 < sql.length() && sql.charAt(position + 1) == quote) {
                position += 2;
            } else {
                return position + 1;
            }
        }
        return UNREADABLE;
    }

    /** A doubled closing quote is part of the name. */
    private int endOfIdentifier(int openingQuote, char closingQuote) {
        int position = sql.indexOf(closingQuote, openingQuote + 1);
        while (position >= 0 && position + 1 < sql.length() && sql.charAt(position + 1) == closingQuote) {
            position = sql.indexOf(closingQuote, position + 2);
        }
        return position < 0 ? UNREADABLE : position + 1;
    }

    private int endOfDollarQuoted(String delimiter, int bodyStart) {
        int closing = sql.indexOf(delimiter, bodyStart);
        return closing < 0 ? UNREADABLE : closing + delimiter.length();
    }

    /** A carriage return before a line feed ends the line in every dialect; a lone one only where the product says. */
    private int endOfLineComment(int start) {
        for (int position = start; position < sql.length(); position++) {
            char c = sql.charAt(position);
            if (c == '\n') {
                return position;
            }
            if (c == '\r') {
                return carriageReturnEndsALine || sql.startsWith("\n", position + 1) ? position : UNREADABLE;
            }
        }
        return sql.length();
    }

    /** Nesting counted where the product nests comments; elsewhere a nested opening reads two ways. */
    private int endOfBlockComment(int start) {
        int depth = 0;
        int position = start;
        while (position < sql.length()) {
            if (sql.startsWith("/*", position)) {
                if (depth > 0 && !commentsNest) {
                    return UNREADABLE;
                }
                depth++;
                position += 2;
            } else if (sql.startsWith("*/", position)) {
                depth--;
                position += 2;
                if (depth == 0) {
                    return position;
                }
            } else {
                position++;
            }
        }
        return UNREADABLE;
    }

    private int endOfWord(int start) {
        int position = start + 1;
        while (position < sql.length() && isWordPart(sql.charAt(position))) {
            position++;
        }
        return position;
    }

    /** Digits after a word character or a dot are part of a name. */
    private boolean startsANumber(int start) {
        char c = sql.charAt(start);
        boolean opens = Character.isDigit(c)
                || (c == '.' && start + 1 < sql.length() && Character.isDigit(sql.charAt(start + 1)));
        return opens && (start == 0 || !isNumberNeighbour(sql.charAt(start - 1)));
    }

    /**
     * The whole word a number starts, dots and a signed exponent included, so {@code 0b1010}, {@code 1_000_000} and
     * {@code 1.e5} leave no tail.
     */
    private int endOfNumber(int start) {
        int position = start + 1;
        while (position < sql.length()) {
            if (!isNumberNeighbour(sql.charAt(position)) && !isExponentSign(position)) {
                return position;
            }
            position++;
        }
        return position;
    }

    /** The {@code +} or {@code -} of {@code 1E+10}. */
    private boolean isExponentSign(int position) {
        char c = sql.charAt(position);
        if (c != '+' && c != '-') {
            return false;
        }
        boolean afterAnE = Character.toUpperCase(sql.charAt(position - 1)) == 'E';
        return afterAnE && position + 1 < sql.length() && Character.isDigit(sql.charAt(position + 1));
    }

    /** PostgreSQL's lexer takes every non-ASCII character into a name, so a word never ends there. */
    private boolean followsNonAscii(int position) {
        return position > 0 && sql.charAt(position - 1) >= 0x80;
    }

    private boolean isDigitAt(int position) {
        return position < sql.length() && Character.isDigit(sql.charAt(position));
    }

    /** PostgreSQL and H2 end a number at a {@code $}, where a dollar quote may open, and start one after its tag. */
    private static boolean isNumberNeighbour(char c) {
        return (isWordPart(c) && c != '$') || c == '.';
    }

    /** PostgreSQL's {@code ident_cont} and SQLite's {@code IdChar}: both take every non-ASCII character into a name. */
    private static boolean isNameCharacter(char c) {
        return c >= 0x80 || Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isWordStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    /** The masked text, and whether it failed closed: everything from some point on became one {@code ?}. */
    record MaskedSql(String text, boolean maskedToTheEnd) {}

    /** One token's end, and whether it is a literal that becomes {@code ?} or text copied as written. */
    private record Token(int end, boolean literal) {

        static Token masked(int end) {
            return new Token(end, true);
        }

        static Token copied(int end) {
            return new Token(end, false);
        }
    }
}
