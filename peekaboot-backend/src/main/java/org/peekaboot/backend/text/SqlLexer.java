package org.peekaboot.backend.text;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.osslabz.jdbc.DatabaseProduct;

/**
 * Reads a statement token by token the way its product does. Where the dialects disagree about a token, or it never
 * ends, the token is unreadable and nothing after it can be read either.
 */
public final class SqlLexer {

    /** Marks a token that runs to the end of the text unterminated, or that no dialect-independent reading covers. */
    public static final int UNREADABLE = -1;

    /** MySQL and MariaDB run the body of an executable comment; an unknown product may be either. */
    private static final Set<DatabaseProduct> EXECUTABLE_COMMENTS =
            EnumSet.of(DatabaseProduct.MYSQL, DatabaseProduct.MARIADB, DatabaseProduct.UNKNOWN);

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

    private static final Set<DatabaseProduct> HASH_COMMENTS_AND_BACKSLASH_ESCAPES =
            EnumSet.of(DatabaseProduct.MYSQL, DatabaseProduct.MARIADB);

    /** Both read {@code [} as an array subscript. {@code #} is an operator of PostgreSQL's and nothing in H2. */
    private static final Set<DatabaseProduct> SUBSCRIPTS_AND_PLAIN_BACKSLASHES =
            EnumSet.of(DatabaseProduct.POSTGRESQL, DatabaseProduct.H2);

    /** The escape character where a backslash is a plain character. With a quote behind it, the literal runs on. */
    private static final Pattern PLAIN_ESCAPE_CLAUSE =
            Pattern.compile("ESCAPE\\s+'\\\\'(?!')", Pattern.CASE_INSENSITIVE);

    /** MySQL's and MariaDB's, which ends at the same quote with NO_BACKSLASH_ESCAPES on. */
    private static final Pattern DOUBLED_ESCAPE_CLAUSE =
            Pattern.compile("ESCAPE\\s+'\\\\\\\\'(?!')", Pattern.CASE_INSENSITIVE);

    private final String sql;
    private final DatabaseProduct product;
    private final boolean commentsMayExecute;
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

    public SqlLexer(String sql, DatabaseProduct product) {
        this.sql = sql;
        this.product = product;
        this.commentsMayExecute = EXECUTABLE_COMMENTS.contains(product);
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

    /** The end of the comment that opens at {@code start}, {@code start} itself when none does, or {@link #UNREADABLE}. */
    public int endOfComment(int start) {
        if (sql.startsWith("--", start)) {
            return endOfLineComment(start);
        }
        return sql.startsWith("/*", start) ? endOfBlockComment(start) : start;
    }

    /**
     * The end of {@code escape '\'}, the escape character of a LIKE, when the word at {@code start} opens it as the
     * product spells a single backslash, else {@code start} itself. Not part of {@link #tokenAt}, so what a caller
     * admits by its tokens does not widen.
     */
    public int endOfEscapeClause(int start) {
        Pattern clause =
                switch (product) {
                    case POSTGRESQL, H2, HSQLDB, SQLITE, ORACLE, SQLSERVER, DERBY -> PLAIN_ESCAPE_CLAUSE;
                    case MYSQL, MARIADB -> DOUBLED_ESCAPE_CLAUSE;
                    default -> null;
                };
        if (clause == null || followsNonAscii(start)) {
            return start;
        }
        Matcher matcher = clause.matcher(sql).region(start, sql.length());
        return matcher.lookingAt() ? matcher.end() : start;
    }

    /**
     * Whether PostgreSQL may take a backslash in an ordinary string for an escape, as
     * {@code standard_conforming_strings} off has it. Only a string that then never ends rules it out.
     */
    public boolean mayEscapeWithBackslashes() {
        if (product != DatabaseProduct.POSTGRESQL || sql.indexOf('\\') < 0) {
            return false;
        }
        int position = 0;
        while (position < sql.length()) {
            boolean string = sql.charAt(position) == '\'';
            position = string ? endOfLiteral(position, '\'', true) : endOfPostgresqlToken(position);
            if (position == UNREADABLE) {
                return !string;
            }
        }
        return true;
    }

    /** Leaves a quote behind a prefix to the caller, and passes the operators {@link #tokenAt} fails closed at. */
    private int endOfPostgresqlToken(int start) {
        char c = sql.charAt(start);
        if (isWordStart(c)) {
            return endOfWord(start);
        }
        boolean operator = c == '#' || c == '[' || sql.startsWith("//", start);
        return operator ? start + 1 : tokenAt(start).end();
    }

    public boolean opensExecutableComment(int start) {
        return commentsMayExecute && (sql.startsWith("/*!", start) || sql.startsWith("/*M!", start));
    }

    public Token tokenAt(int start) {
        return switch (sql.charAt(start)) {
            case '-', '/', '#' -> commentAt(start);
            case '\'', '"', '`', '[' -> quotedAt(start);
            case '$' -> dollarQuotedAt(start);
            case ':', '@' -> new Token(TokenType.TEXT, opensATclParameter(start) ? UNREADABLE : start + 1);
            default -> wordOrNumberAt(start);
        };
    }

    /**
     * As {@link #tokenAt}, but some of what the dialects read differently is read the way the product does with its
     * default settings. For a caller that only describes the statement: what it admits must not depend on a guess.
     */
    public Token likelyTokenAt(int start) {
        Token token = tokenAt(start);
        return token.end() == UNREADABLE ? productsOwnReading(start, token) : token;
    }

    private Token productsOwnReading(int start, Token unreadable) {
        char c = sql.charAt(start);
        if (HASH_COMMENTS_AND_BACKSLASH_ESCAPES.contains(product)) {
            return switch (c) {
                case '#' -> new Token(TokenType.COMMENT, endOfLineComment(start));
                case '\'', '"' -> new Token(TokenType.STRING, endOfLiteral(start, c, true));
                default -> unreadable;
            };
        }
        if (SUBSCRIPTS_AND_PLAIN_BACKSLASHES.contains(product)) {
            return switch (c) {
                case '#', '[' -> new Token(TokenType.TEXT, start + 1);
                // a doubled quote is all that does not end it, as in a quoted name
                case '\'' -> new Token(TokenType.STRING, endOfIdentifier(start, c));
                default -> unreadable;
            };
        }
        return unreadable;
    }

    /** A comment opening at {@code start}, else the single character there. */
    private Token commentAt(int start) {
        if (sql.startsWith("--", start)) {
            boolean comment = !dashDashNeedsASpace || start + 2 == sql.length() || sql.charAt(start + 2) <= ' ';
            // MySQL needs an ASCII space or control character after --, a--'x' there subtracts a string
            return new Token(TokenType.COMMENT, comment ? endOfLineComment(start) : UNREADABLE);
        }
        if (sql.startsWith("/*!", start)
                || sql.startsWith("/*M!", start)
                || sql.charAt(start) == '#'
                || sql.startsWith("//", start)) {
            // MySQL and MariaDB run the body of /*! and /*M!, MySQL reads # as a comment, H2 reads // as one, where
            // others read them otherwise
            return new Token(TokenType.COMMENT, UNREADABLE);
        }
        if (sql.startsWith("/*", start)) {
            return new Token(TokenType.COMMENT, endOfBlockComment(start));
        }
        return new Token(TokenType.TEXT, start + 1);
    }

    private Token quotedAt(int start) {
        char quote = sql.charAt(start);
        if (quote == '[') {
            // a name in SQL Server, an array subscript in PostgreSQL, so a quote inside reads two ways
            return new Token(TokenType.QUOTED_NAME, bracketsAreNames ? endOfIdentifier(start, ']') : UNREADABLE);
        }
        if (quote == '`') {
            // a name quote in MySQL, MariaDB and SQLite, otherwise a quote inside reads two ways
            return new Token(TokenType.QUOTED_NAME, backticksAreNames ? endOfIdentifier(start, quote) : UNREADABLE);
        }
        if (tripleQuotesAreUnreadable && sql.startsWith(String.valueOf(quote).repeat(3), start)) {
            // an unknown product may read '''a'x''' as doubled quotes or as an empty string and more strings
            return new Token(TokenType.STRING, UNREADABLE);
        }
        return quote == '"' && !doubleQuotesAreLiterals
                ? new Token(TokenType.QUOTED_NAME, endOfIdentifier(start, quote))
                : new Token(TokenType.STRING, endOfLiteral(start, quote, false));
    }

    /** A dollar-quoted string or SQL Server money ({@code $12.50}, {@code $.99}) opening at {@code start}, else the {@code $}. */
    private Token dollarQuotedAt(int start) {
        if (dollarQuotes && start > 0 && isNameCharacter(sql.charAt(start - 1))) {
            // PostgreSQL reads a€$b$ and €1$a$ on as a name, and before 15 1a$b$ as 1 and the name a$b$
            return new Token(TokenType.TEXT, UNREADABLE);
        }
        if (opensATclParameter(start)) {
            return new Token(TokenType.TEXT, UNREADABLE);
        }
        if (isDigitAt(start + 1) || (sql.startsWith(".", start + 1) && isDigitAt(start + 2))) {
            // a PostgreSQL $1 masks to the ? a JDBC placeholder already is
            return new Token(TokenType.NUMBER, endOfNumber(start + 1));
        }
        if (!dollarQuotes) {
            // MySQL reads $$ as a name, SQLite $a$ as a parameter, so reading a dollar quote would end a literal early
            return new Token(TokenType.TEXT, UNREADABLE);
        }
        Matcher delimiter = DOLLAR_QUOTE_DELIMITER.matcher(sql).region(start, sql.length());
        return delimiter.lookingAt()
                ? new Token(TokenType.STRING, endOfDollarQuoted(delimiter.group(), delimiter.end()))
                : new Token(TokenType.TEXT, start + 1);
    }

    /** SQLite reads {@code $1(it's)} as one parameter: a sigil, name characters, then anything up to a space or ). */
    private boolean opensATclParameter(int sigil) {
        return tclParameters && sigil + 1 < sql.length() && isNameCharacter(sql.charAt(sigil + 1));
    }

    private Token wordOrNumberAt(int start) {
        if (isWordStart(sql.charAt(start))) {
            return wordAt(start);
        }
        return startsANumber(start)
                ? new Token(TokenType.NUMBER, endOfNumber(start))
                : new Token(TokenType.TEXT, start + 1);
    }

    /** A whole word, so a prefix is never the tail of an identifier such as {@code seq'x'}. */
    private Token wordAt(int start) {
        int end = endOfWord(start);
        String word = sql.substring(start, end).toUpperCase(Locale.ROOT);
        if (sql.startsWith("'", end)) {
            if (STRING_PREFIXES.contains(word)) {
                // PostgreSQL reads €E'a\' as the name €E and a standard string
                boolean escapeString = escapeStrings && "E".equals(word) && !followsNonAscii(start);
                return new Token(TokenType.STRING, endOfLiteral(end, '\'', escapeString));
            }
            if (ORACLE_QUOTE_PREFIXES.contains(word)) {
                return new Token(TokenType.STRING, UNREADABLE);
            }
        }
        if ("U".equals(word) && sql.startsWith("&'", end)) {
            return new Token(TokenType.STRING, endOfLiteral(end + 1, '\'', false));
        }
        return new Token(TokenType.TEXT, end);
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

    public int endOfWord(int start) {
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

    public static boolean isWordStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    public enum TokenType {
        STRING,
        NUMBER,
        QUOTED_NAME,
        COMMENT,
        /** A whole word, or any other single character. */
        TEXT
    }

    /** {@code end} is {@link #UNREADABLE} where the token cannot be read. */
    public record Token(TokenType type, int end) {}
}
